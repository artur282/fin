//! Automatic update check for the Fin desktop shell.
//!
//! The check runs at most once per launch, in a background thread, against the
//! public GitHub latest-release API. On Linux the running AppImage is replaced
//! in place; on Windows the NSIS installer (`*-setup.exe`) is downloaded and
//! launched with the Tauri update flags. In both cases the asset is accepted
//! only when its SHA-256 matches the `SHA256SUMS` asset AND the sums carry a
//! valid Ed25519 signature (`SHA256SUMS.sig`). Every failure is logged to
//! stderr and leaves the installed app untouched.

use std::fs::{self, File};
use std::io::{self, Read};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, Once};
use std::time::Duration;

use reqwest::blocking::Client;
use semver::Version;
use serde::Deserialize;
use sha2::{Digest, Sha256};

const CURRENT_VERSION: &str = env!("CARGO_PKG_VERSION");
const DEFAULT_REPO: &str = "artur282/fin";
const USER_AGENT: &str = "fin-desktop-updater";
const CHECKSUMS_ASSET_NAME: &str = "SHA256SUMS";
const SIGNATURE_ASSET_NAME: &str = "SHA256SUMS.sig";
/// Ed25519 public key (raw 32 bytes) for the release checksum signature.
const CHECKSUMS_PUBLIC_KEY: [u8; 32] = [
    0xe5, 0xa6, 0x72, 0xc1, 0x4b, 0x7c, 0xcf, 0x65, 0xcd, 0x9e, 0x12, 0xea, 0x43, 0x10, 0xf4, 0x77,
    0xce, 0xd3, 0x58, 0x5f, 0x0e, 0x47, 0x79, 0x7e, 0xf5, 0xf7, 0x24, 0xe4, 0x65, 0xbb, 0x67, 0x8c,
];
const APPIMAGE_EXTENSION: &str = ".appimage";
/// Tauri's NSIS bundle names the installer `<Product>_<version>_<arch>-setup.exe`.
const WINDOWS_INSTALLER_SUFFIX: &str = "-setup.exe";
/// Tauri's NSIS update flags: passive progress UI, update mode (skips reinstall
/// prompts) and relaunch after the install finishes.
const WINDOWS_INSTALLER_ARGS: [&str; 3] = ["/P", "/UPDATE", "/R"];
const HTTP_TIMEOUT: Duration = Duration::from_secs(30);

/// One downloadable file attached to a GitHub release.
#[derive(Debug, Clone, Deserialize)]
pub(crate) struct ReleaseAsset {
    pub(crate) name: String,
    #[serde(default)]
    pub(crate) browser_download_url: String,
}

/// The subset of the GitHub latest-release payload the updater relies on.
#[derive(Debug, Clone, Deserialize)]
pub(crate) struct Release {
    pub(crate) tag_name: String,
    #[serde(default)]
    pub(crate) html_url: String,
    #[serde(default)]
    pub(crate) draft: bool,
    #[serde(default)]
    pub(crate) prerelease: bool,
    #[serde(default)]
    pub(crate) assets: Vec<ReleaseAsset>,
}

static STARTED: Once = Once::new();
static READY_VERSION: Mutex<Option<String>> = Mutex::new(None);

/// How the running installation is replaced.
enum UpdateTarget {
    /// Linux AppImage replaced in place on disk.
    AppImage(PathBuf),
    /// Windows NSIS installer launched and the app exits so it can install.
    WindowsInstaller,
}

/// Starts the update check once and returns immediately.
///
/// The network work happens on a detached thread, so the caller never blocks
/// the UI. Later calls in the same process are ignored.
pub fn spawn_background_update_check() {
    STARTED.call_once(|| {
        if !auto_update_enabled(env_value("FIN_DESKTOP_AUTO_UPDATE").as_deref()) {
            eprintln!("[updater] update check disabled by FIN_DESKTOP_AUTO_UPDATE=0");
            return;
        }

        let Some(target) = update_target() else {
            return;
        };

        let url = resolve_release_url(
            env_value("FIN_DESKTOP_UPDATE_URL").as_deref(),
            env_value("FIN_DESKTOP_UPDATE_REPO").as_deref(),
        );

        let thread = std::thread::Builder::new()
            .name("fin-desktop-updater".to_string())
            .spawn(move || match check_and_install(&url, &target) {
                Ok(true) => std::process::exit(0),
                Ok(false) => {}
                Err(error) => eprintln!("[updater] update check failed: {error}"),
            });

        if let Err(error) = thread {
            eprintln!("[updater] cannot start the update thread: {error}");
        }
    });
}

/// Picks the update target for the running platform, or logs why it is skipped.
fn update_target() -> Option<UpdateTarget> {
    if cfg!(windows) {
        let exe = match std::env::current_exe() {
            Ok(exe) => exe,
            Err(error) => {
                eprintln!(
                    "[updater] cannot resolve the running executable: {error}; update skipped"
                );
                return None;
            }
        };
        if cfg!(debug_assertions) || is_local_build_exe(&exe) {
            eprintln!("[updater] local build {}; update skipped", exe.display());
            return None;
        }
        Some(UpdateTarget::WindowsInstaller)
    } else {
        let Some(appimage) = env_value("APPIMAGE").map(PathBuf::from) else {
            eprintln!("[updater] not running as AppImage; update skipped");
            return None;
        };
        Some(UpdateTarget::AppImage(appimage))
    }
}

/// Reports whether the executable lives inside a Cargo `target/{debug,release}`
/// build directory, so a development run never installs an update over itself.
pub(crate) fn is_local_build_exe(path: &Path) -> bool {
    let parts: Vec<String> = path
        .components()
        .map(|part| part.as_os_str().to_string_lossy().to_ascii_lowercase())
        .collect();
    parts
        .windows(2)
        .any(|pair| pair[0] == "target" && matches!(pair[1].as_str(), "debug" | "release"))
}

/// Reports whether the opt-out switch allows an update check.
pub(crate) fn auto_update_enabled(value: Option<&str>) -> bool {
    !matches!(value.map(str::trim), Some("0"))
}

/// Resolves the release endpoint from the explicit override, then the repo.
pub(crate) fn resolve_release_url(override_url: Option<&str>, repo: Option<&str>) -> String {
    if let Some(url) = override_url.map(str::trim).filter(|url| !url.is_empty()) {
        return url.to_string();
    }
    let repo = repo
        .map(str::trim)
        .filter(|repo| !repo.is_empty())
        .unwrap_or(DEFAULT_REPO)
        .trim_end_matches('/');
    format!("https://api.github.com/repos/{repo}/releases/latest")
}

/// Parses a GitHub release payload, rejecting drafts and prereleases.
pub(crate) fn parse_release(body: &str) -> Result<Release, String> {
    let release: Release =
        serde_json::from_str(body).map_err(|error| format!("invalid release JSON: {error}"))?;
    if release.tag_name.trim().is_empty() {
        return Err("release JSON has no tag_name".to_string());
    }
    if release.draft {
        return Err(format!("release {} is a draft; ignored", release.tag_name));
    }
    if release.prerelease {
        return Err(format!(
            "release {} is a prerelease; ignored",
            release.tag_name
        ));
    }
    Ok(release)
}

/// Parses a release tag such as `v1.2.3` into a semver version.
pub(crate) fn parse_version(raw: &str) -> Result<Version, String> {
    let trimmed = raw.trim();
    let without_prefix = trimmed.strip_prefix(['v', 'V']).unwrap_or(trimmed);
    Version::parse(without_prefix).map_err(|error| format!("invalid version {trimmed:?}: {error}"))
}

/// Reports whether `candidate` is strictly newer than `current`.
pub(crate) fn is_newer(current: &str, candidate: &str) -> bool {
    match (parse_version(current), parse_version(candidate)) {
        (Ok(current), Ok(candidate)) => candidate > current,
        _ => false,
    }
}

/// Reports whether an asset name uses the AppImage extension.
pub(crate) fn is_appimage_name(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    lower.ends_with(APPIMAGE_EXTENSION) && lower.len() > APPIMAGE_EXTENSION.len()
}

/// Finds the AppImage asset.
pub(crate) fn appimage_asset(release: &Release) -> Option<&ReleaseAsset> {
    release
        .assets
        .iter()
        .find(|asset| is_appimage_name(&asset.name))
}

/// Reports whether an asset name is a Tauri NSIS installer (`*-setup.exe`),
/// not the raw portable application executable.
pub(crate) fn is_windows_installer_name(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    lower.ends_with(WINDOWS_INSTALLER_SUFFIX) && lower.len() > WINDOWS_INSTALLER_SUFFIX.len()
}

/// Finds the Windows NSIS installer asset.
pub(crate) fn windows_installer_asset(release: &Release) -> Option<&ReleaseAsset> {
    release
        .assets
        .iter()
        .find(|asset| is_windows_installer_name(&asset.name))
}

/// Arguments passed to the NSIS installer when applying an update.
pub(crate) fn windows_installer_args() -> &'static [&'static str] {
    &WINDOWS_INSTALLER_ARGS
}

/// Finds the SHA256SUMS asset.
pub(crate) fn checksums_asset(release: &Release) -> Option<&ReleaseAsset> {
    release
        .assets
        .iter()
        .find(|asset| asset.name.eq_ignore_ascii_case(CHECKSUMS_ASSET_NAME))
}

/// Finds the detached Ed25519 signature of SHA256SUMS.
pub(crate) fn signature_asset(release: &Release) -> Option<&ReleaseAsset> {
    release
        .assets
        .iter()
        .find(|asset| asset.name.eq_ignore_ascii_case(SIGNATURE_ASSET_NAME))
}

/// Verifies the release signature over the exact SHA256SUMS bytes with the
/// embedded key. The signature asset is hex-encoded so the binary needs no
/// base64 dependency.
pub(crate) fn verify_sums_signature(sums: &str, signature_hex: &str) -> Result<(), String> {
    verify_ed25519(&CHECKSUMS_PUBLIC_KEY, sums.as_bytes(), signature_hex)
}

fn verify_ed25519(public_key: &[u8], message: &[u8], signature_hex: &str) -> Result<(), String> {
    let signature = decode_hex(signature_hex)?;
    ring::signature::UnparsedPublicKey::new(&ring::signature::ED25519, public_key)
        .verify(message, &signature)
        .map_err(|_| "SHA256SUMS signature is not valid".to_string())
}

fn decode_hex(value: &str) -> Result<Vec<u8>, String> {
    let value = value.trim();
    if !value.len().is_multiple_of(2) {
        return Err("the signature is not valid hex".to_string());
    }
    let mut bytes = Vec::with_capacity(value.len() / 2);
    for pair in value.as_bytes().as_chunks::<2>().0 {
        let text = std::str::from_utf8(pair).map_err(|_| "the signature is not valid hex")?;
        let byte = u8::from_str_radix(text, 16).map_err(|_| "the signature is not valid hex")?;
        bytes.push(byte);
    }
    Ok(bytes)
}

/// Reads the expected hash of `file_name` from a SHA256SUMS document.
pub(crate) fn parse_sha256sums(sums: &str, file_name: &str) -> Option<String> {
    let wanted = base_name(file_name);
    sums.lines().find_map(|line| {
        let line = line.trim();
        if line.is_empty() || line.starts_with('#') {
            return None;
        }
        let (hash, rest) = line.split_once(char::is_whitespace)?;
        if !is_sha256_hex(hash) {
            return None;
        }
        let listed = rest.trim_start();
        let listed = listed.strip_prefix('*').unwrap_or(listed).trim();
        (base_name(listed) == wanted).then(|| hash.to_ascii_lowercase())
    })
}

fn base_name(value: &str) -> &str {
    value.rsplit('/').next().unwrap_or(value)
}

fn is_sha256_hex(value: &str) -> bool {
    value.len() == 64 && value.bytes().all(|byte| byte.is_ascii_hexdigit())
}

/// Verifies the SHA-256 of a file against an expected hex digest.
pub(crate) fn verify_sha256_file(path: &Path, expected: &str) -> Result<(), String> {
    let actual = sha256_file(path)?;
    let expected = expected.trim();
    if actual.eq_ignore_ascii_case(expected) {
        Ok(())
    } else {
        Err(format!(
            "checksum mismatch for {}: expected {expected}, got {actual}",
            path.display()
        ))
    }
}

fn sha256_file(path: &Path) -> Result<String, String> {
    let mut file =
        File::open(path).map_err(|error| format!("cannot open {}: {error}", path.display()))?;
    let mut hasher = Sha256::new();
    let mut buffer = [0_u8; 64 * 1024];
    loop {
        let read = file
            .read(&mut buffer)
            .map_err(|error| format!("cannot read {}: {error}", path.display()))?;
        if read == 0 {
            break;
        }
        hasher.update(&buffer[..read]);
    }
    Ok(to_hex(&hasher.finalize()))
}

fn to_hex(bytes: &[u8]) -> String {
    use std::fmt::Write as _;
    let mut hex = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        let _ = write!(hex, "{byte:02x}");
    }
    hex
}

fn env_value(key: &str) -> Option<String> {
    std::env::var(key)
        .ok()
        .map(|value| value.trim().to_string())
        .filter(|value| !value.is_empty())
}

fn build_client() -> Result<Client, String> {
    Client::builder()
        .user_agent(USER_AGENT)
        .timeout(HTTP_TIMEOUT)
        .connect_timeout(Duration::from_secs(10))
        .build()
        .map_err(|error| format!("cannot build the HTTP client: {error}"))
}

/// Checks the latest release and installs it when newer.
///
/// Returns `Ok(true)` when the Windows installer was launched and the process
/// must exit so the installer can replace the app files.
fn check_and_install(url: &str, target: &UpdateTarget) -> Result<bool, String> {
    let client = build_client()?;
    eprintln!("[updater] checking {url}");
    let body = fetch_text(&client, url)?;
    let release = parse_release(&body)?;
    if !is_newer(CURRENT_VERSION, &release.tag_name) {
        eprintln!("[updater] no release newer than {CURRENT_VERSION}; nothing to do");
        return Ok(false);
    }
    let version = parse_version(&release.tag_name)?;
    eprintln!(
        "[updater] {version} is newer than {CURRENT_VERSION} ({}); updating",
        release.html_url
    );
    match target {
        UpdateTarget::AppImage(appimage) => {
            install_release(&client, &release, appimage)?;
            if let Ok(mut slot) = READY_VERSION.lock() {
                *slot = Some(version.to_string());
            }
            eprintln!("[updater] {version} installed; restart Fin to use it");
            Ok(false)
        }
        UpdateTarget::WindowsInstaller => {
            let installer = install_release_windows(&client, &release, &version)?;
            eprintln!(
                "[updater] {version} installer launched from {}; exiting to install",
                installer.display()
            );
            Ok(true)
        }
    }
}

fn fetch_text(client: &Client, url: &str) -> Result<String, String> {
    client
        .get(url)
        .send()
        .and_then(reqwest::blocking::Response::error_for_status)
        .map_err(|error| describe_request_error(url, &error))?
        .text()
        .map_err(|error| format!("cannot read the response from {url}: {error}"))
}

/// Formats a request failure together with its underlying causes.
///
/// `reqwest` only shows "error sending request" in its own Display, which hides
/// DNS, TLS and connection failures that a user needs to act on.
fn describe_request_error(url: &str, error: &reqwest::Error) -> String {
    use std::error::Error as _;
    let mut message = format!("request to {url} failed: {error}");
    let mut source = error.source();
    while let Some(cause) = source {
        message.push_str(&format!(": {cause}"));
        source = cause.source();
    }
    message
}

/// Downloads and verifies the signed `SHA256SUMS` asset and returns the expected
/// SHA-256 for `file_name`.
fn verified_checksum(
    client: &Client,
    release: &Release,
    file_name: &str,
) -> Result<String, String> {
    let checksums = checksums_asset(release).ok_or_else(|| {
        format!(
            "release {} has no {CHECKSUMS_ASSET_NAME} asset",
            release.tag_name
        )
    })?;
    let signature = signature_asset(release).ok_or_else(|| {
        format!(
            "release {} has no {SIGNATURE_ASSET_NAME} asset",
            release.tag_name
        )
    })?;

    let sums = fetch_text(client, &checksums.browser_download_url)?;
    let signature = fetch_text(client, &signature.browser_download_url)?;
    verify_sums_signature(&sums, &signature)?;
    parse_sha256sums(&sums, file_name)
        .ok_or_else(|| format!("{CHECKSUMS_ASSET_NAME} has no checksum for {file_name}"))
}

fn install_release(client: &Client, release: &Release, appimage: &Path) -> Result<(), String> {
    let file_name = appimage
        .file_name()
        .and_then(|name| name.to_str())
        .ok_or_else(|| format!("cannot read the file name of {}", appimage.display()))?
        .to_string();

    let asset = appimage_asset(release)
        .ok_or_else(|| format!("release {} has no .AppImage asset", release.tag_name))?;
    let expected = verified_checksum(client, release, &file_name)?;

    let directory = appimage
        .parent()
        .filter(|parent| !parent.as_os_str().is_empty())
        .map(Path::to_path_buf)
        .unwrap_or_else(|| PathBuf::from("."));
    let temporary = directory.join(format!(".{file_name}.update-{}.tmp", std::process::id()));

    eprintln!("[updater] downloading {}", asset.name);
    let installed = (|| -> Result<(), String> {
        download_to(client, &asset.browser_download_url, &temporary)?;
        verify_sha256_file(&temporary, &expected)?;
        make_executable(&temporary)?;
        fs::rename(&temporary, appimage)
            .map_err(|error| format!("cannot replace {}: {error}", appimage.display()))
    })();

    if installed.is_err() {
        if let Err(error) = fs::remove_file(&temporary) {
            if error.kind() != io::ErrorKind::NotFound {
                eprintln!(
                    "[updater] cannot remove the temporary file {}: {error}",
                    temporary.display()
                );
            }
        }
    }

    installed
}

/// Downloads, verifies and launches the Windows NSIS installer.
///
/// The verified installer is kept in the temp directory because it is still
/// running after this process exits to let it replace the installed files.
fn install_release_windows(
    client: &Client,
    release: &Release,
    version: &Version,
) -> Result<PathBuf, String> {
    let asset = windows_installer_asset(release).ok_or_else(|| {
        format!(
            "release {} has no {WINDOWS_INSTALLER_SUFFIX} asset",
            release.tag_name
        )
    })?;
    let expected = verified_checksum(client, release, &asset.name)?;
    let destination = std::env::temp_dir().join(format!(
        "fin-desktop-{version}-{}-setup.exe",
        std::process::id()
    ));

    eprintln!("[updater] downloading {}", asset.name);
    let prepared = (|| -> Result<(), String> {
        download_to(client, &asset.browser_download_url, &destination)?;
        verify_sha256_file(&destination, &expected)
    })();

    if let Err(error) = prepared {
        let _ = fs::remove_file(&destination);
        return Err(error);
    }

    if let Err(error) = launch_windows_installer(&destination) {
        let _ = fs::remove_file(&destination);
        return Err(error);
    }

    Ok(destination)
}

fn launch_windows_installer(installer: &Path) -> Result<(), String> {
    std::process::Command::new(installer)
        .args(windows_installer_args())
        .spawn()
        .map(|_| ())
        .map_err(|error| format!("cannot start {}: {error}", installer.display()))
}

fn download_to(client: &Client, url: &str, destination: &Path) -> Result<(), String> {
    let mut response = client
        .get(url)
        .send()
        .and_then(reqwest::blocking::Response::error_for_status)
        .map_err(|error| describe_request_error(url, &error))?;
    let mut file = File::create(destination)
        .map_err(|error| format!("cannot create {}: {error}", destination.display()))?;
    io::copy(&mut response, &mut file)
        .map_err(|error| format!("cannot write {}: {error}", destination.display()))?;
    file.sync_all()
        .map_err(|error| format!("cannot flush {}: {error}", destination.display()))
}

fn make_executable(path: &Path) -> Result<(), String> {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mut permissions = fs::metadata(path)
            .map_err(|error| format!("cannot stat {}: {error}", path.display()))?
            .permissions();
        permissions.set_mode(0o755);
        fs::set_permissions(path, permissions)
            .map_err(|error| format!("cannot make {} executable: {error}", path.display()))?;
    }
    #[cfg(not(unix))]
    {
        let _ = path;
    }
    Ok(())
}

pub fn ready_version() -> Option<String> {
    READY_VERSION.lock().ok().and_then(|slot| slot.clone())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};

    const RELEASE_FIXTURE: &str = r#"{
        "url": "https://api.github.com/repos/artur282/fin/releases/123",
        "html_url": "https://github.com/artur282/fin/releases/tag/v0.2.0",
        "tag_name": "v0.2.0",
        "name": "Fin 0.2.0",
        "draft": false,
        "prerelease": false,
        "assets": [
            {
                "name": "Fin_0.2.0_amd64.AppImage",
                "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/Fin_0.2.0_amd64.AppImage"
            },
            {
                "name": "SHA256SUMS",
                "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/SHA256SUMS"
            },
            {
                "name": "SHA256SUMS.sig",
                "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/SHA256SUMS.sig"
            },
            {
                "name": "Fin_0.2.0_amd64.deb",
                "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/Fin_0.2.0_amd64.deb"
            }
        ]
    }"#;

    const HASH_A: &str = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    const HASH_B: &str = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";
    // A throwaway Ed25519 keypair that signs exactly HASH_A + two spaces +
    // "Fin_0.2.0_amd64.AppImage\n"; it exists only for this test.
    const TEST_PUBLIC_KEY: &str =
        "909f1633e43cac306dd01a6a7f191239c88caad7665fa2c1b470c47d6fcd8e70";
    const TEST_SIGNATURE: &str = "00fa844b833a1990911e8b6003a74971acf4c73c5648be5fa6c565584a094aebf0c97875c6f1b438cb7f8c9526cf2fbee6589ae442fcacd1990973b359ed7a09";

    #[test]
    fn the_checksum_signature_verifies_the_exact_sums_bytes() {
        let sums = format!("{HASH_A}  Fin_0.2.0_amd64.AppImage\n");
        let public = decode_hex(TEST_PUBLIC_KEY).expect("fixture key must decode");
        verify_ed25519(&public, sums.as_bytes(), TEST_SIGNATURE)
            .expect("the fixture signature must verify");

        let tampered = format!("{HASH_B}  Fin_0.2.0_amd64.AppImage\n");
        let error = verify_ed25519(&public, tampered.as_bytes(), TEST_SIGNATURE)
            .expect_err("a tampered checksum file must be rejected");
        assert!(error.contains("signature"), "unexpected error: {error}");

        assert!(verify_ed25519(&public, sums.as_bytes(), "abc").is_err());
        assert!(verify_ed25519(&public, sums.as_bytes(), "zz").is_err());
        assert!(verify_ed25519(&public, sums.as_bytes(), "").is_err());
    }

    #[test]
    fn only_newer_semver_tags_trigger_an_update() {
        assert!(is_newer("0.1.0", "v0.2.0"));
        assert!(is_newer("0.1.0", "v0.1.1"));
        assert!(is_newer("0.1.0", "0.2.0"));
        assert!(!is_newer("0.2.0", "v0.2.0"));
        assert!(!is_newer("0.2.0", "v0.1.9"));
        assert!(!is_newer("0.2.0", "not-a-version"));
    }

    #[test]
    fn release_fixture_parses_tag_url_and_assets() {
        let release = parse_release(RELEASE_FIXTURE).expect("fixture must parse");
        assert_eq!(release.tag_name, "v0.2.0");
        assert_eq!(
            release.html_url,
            "https://github.com/artur282/fin/releases/tag/v0.2.0"
        );
        assert_eq!(release.assets.len(), 4);
        assert!(!release.draft);
        assert!(!release.prerelease);

        let appimage = appimage_asset(&release).expect("fixture has an AppImage");
        assert_eq!(appimage.name, "Fin_0.2.0_amd64.AppImage");
        let sums = checksums_asset(&release).expect("fixture has SHA256SUMS");
        assert_eq!(sums.name, "SHA256SUMS");
        let signature = signature_asset(&release).expect("fixture has SHA256SUMS.sig");
        assert_eq!(signature.name, "SHA256SUMS.sig");
    }

    #[test]
    fn release_without_assets_parses_and_has_no_download_target() {
        let body = r#"{"tag_name": "v0.3.0", "html_url": "https://example.test/release"}"#;
        let release = parse_release(body).expect("release without assets must parse");
        assert!(release.assets.is_empty());
        assert!(appimage_asset(&release).is_none());
        assert!(checksums_asset(&release).is_none());
        assert!(signature_asset(&release).is_none());

        let empty = r#"{"tag_name": "v0.3.0", "assets": []}"#;
        let release = parse_release(empty).expect("empty assets must parse");
        assert!(release.assets.is_empty());
        assert!(appimage_asset(&release).is_none());
    }

    #[test]
    fn draft_and_prerelease_releases_are_ignored() {
        let draft = r#"{"tag_name": "v9.9.9", "draft": true, "assets": []}"#;
        let error = parse_release(draft).expect_err("draft must be ignored");
        assert!(error.contains("draft"), "unexpected error: {error}");

        let prerelease = r#"{"tag_name": "v9.9.9", "prerelease": true, "assets": []}"#;
        let error = parse_release(prerelease).expect_err("prerelease must be ignored");
        assert!(error.contains("prerelease"), "unexpected error: {error}");
    }

    #[test]
    fn sha256sums_file_parses_both_checksum_formats() {
        let sums = format!("{HASH_A}  Fin_0.2.0_amd64.AppImage\n{HASH_B} *Fin_0.2.0_amd64.deb\n");
        assert_eq!(
            parse_sha256sums(&sums, "Fin_0.2.0_amd64.AppImage").as_deref(),
            Some(HASH_A)
        );
        assert_eq!(
            parse_sha256sums(&sums, "Fin_0.2.0_amd64.deb").as_deref(),
            Some(HASH_B)
        );

        let uppercase = format!(
            "{}  ./dist/Fin_0.2.0_amd64.AppImage\n",
            HASH_A.to_uppercase()
        );
        assert_eq!(
            parse_sha256sums(&uppercase, "Fin_0.2.0_amd64.AppImage").as_deref(),
            Some(HASH_A)
        );
    }

    #[test]
    fn sha256sums_without_the_appimage_entry_returns_none() {
        let other_release = format!("{HASH_B}  Fin_0.1.0_amd64.AppImage\n");
        assert_eq!(
            parse_sha256sums(&other_release, "Fin_0.2.0_amd64.AppImage"),
            None
        );
        assert_eq!(parse_sha256sums("", "Fin.AppImage"), None);
        assert_eq!(
            parse_sha256sums("not-a-hash  Fin.AppImage\n", "Fin.AppImage"),
            None
        );
        assert_eq!(
            parse_sha256sums("abc123  Fin.AppImage\n", "Fin.AppImage"),
            None
        );
    }

    #[test]
    fn auto_update_is_disabled_only_by_an_explicit_zero() {
        assert!(!auto_update_enabled(Some("0")));
        assert!(!auto_update_enabled(Some(" 0 ")));
        assert!(auto_update_enabled(Some("1")));
        assert!(auto_update_enabled(Some("")));
        assert!(auto_update_enabled(None));
    }

    #[test]
    fn appimage_assets_are_detected_by_extension_only() {
        assert!(is_appimage_name("Fin_0.2.0_amd64.AppImage"));
        assert!(is_appimage_name("fin.AppImage"));
        assert!(!is_appimage_name("Fin_0.2.0_amd64.AppImage.sha256"));
        assert!(!is_appimage_name("Fin_0.2.0_amd64.deb"));
        assert!(!is_appimage_name("SHA256SUMS"));
        assert!(!is_appimage_name("AppImage"));
    }

    #[test]
    fn windows_installer_names_require_the_setup_suffix() {
        assert!(is_windows_installer_name("Fin_0.2.8_x64-setup.exe"));
        assert!(is_windows_installer_name("Fin_0.2.8_arm64-setup.exe"));
        assert!(is_windows_installer_name("FIN_0.2.8_X64-SETUP.EXE"));
        assert!(!is_windows_installer_name("Fin.exe"));
        assert!(!is_windows_installer_name("Fin_0.2.8_x64.exe"));
        assert!(!is_windows_installer_name("Fin_0.2.8_x64.msi"));
        assert!(!is_windows_installer_name("Fin_0.2.8_x64-setup.exe.sig"));
        assert!(!is_windows_installer_name("-setup.exe"));
    }

    #[test]
    fn windows_installer_asset_skips_the_portable_executable() {
        let body = r#"{
            "tag_name": "v0.2.8",
            "assets": [
                {"name": "Fin.exe", "browser_download_url": "https://example.test/Fin.exe"},
                {"name": "Fin_0.2.8_x64.msi", "browser_download_url": "https://example.test/Fin_0.2.8_x64.msi"},
                {"name": "Fin_0.2.8_x64-setup.exe", "browser_download_url": "https://example.test/Fin_0.2.8_x64-setup.exe"}
            ]
        }"#;
        let release = parse_release(body).expect("fixture must parse");
        let installer = windows_installer_asset(&release).expect("setup exe must be selected");
        assert_eq!(installer.name, "Fin_0.2.8_x64-setup.exe");
        assert_eq!(
            installer.browser_download_url,
            "https://example.test/Fin_0.2.8_x64-setup.exe"
        );

        let portable_only = r#"{"tag_name": "v0.2.8", "assets": [{"name": "Fin.exe"}]}"#;
        let release = parse_release(portable_only).expect("fixture must parse");
        assert!(windows_installer_asset(&release).is_none());
    }

    #[test]
    fn windows_updates_launch_the_installer_with_tauri_update_flags() {
        assert_eq!(windows_installer_args(), ["/P", "/UPDATE", "/R"]);
    }

    #[test]
    fn local_cargo_builds_are_not_treated_as_installed_apps() {
        let release = Path::new("repo")
            .join("apps")
            .join("fin-desktop")
            .join("src-tauri")
            .join("target")
            .join("release")
            .join("fin-desktop.exe");
        let debug = Path::new("repo")
            .join("apps")
            .join("fin-desktop")
            .join("src-tauri")
            .join("target")
            .join("debug")
            .join("fin-desktop");
        assert!(is_local_build_exe(&release));
        assert!(is_local_build_exe(&debug));
        assert!(!is_local_build_exe(
            &Path::new("Users")
                .join("me")
                .join("AppData")
                .join("Local")
                .join("Fin")
                .join("Fin.exe")
        ));
        assert!(!is_local_build_exe(
            &Path::new("usr").join("bin").join("fin-desktop")
        ));
        assert!(!is_local_build_exe(
            &Path::new("repo").join("target").join("fin-desktop")
        ));
    }

    #[test]
    fn checksum_verification_accepts_the_matching_file_and_rejects_mismatch() {
        static COUNTER: AtomicUsize = AtomicUsize::new(0);
        let path = std::env::temp_dir().join(format!(
            "fin-updater-check-{}-{}.bin",
            std::process::id(),
            COUNTER.fetch_add(1, Ordering::Relaxed)
        ));
        fs::write(&path, b"abc").expect("temporary file must be writable");

        let accepted = verify_sha256_file(&path, HASH_A);
        let rejected = verify_sha256_file(&path, HASH_B);
        let _ = fs::remove_file(&path);

        accepted.expect("sha256 of \"abc\" must match the known digest");
        let error = rejected.expect_err("a wrong digest must be rejected");
        assert!(
            error.contains("checksum mismatch"),
            "unexpected error: {error}"
        );
    }

    #[test]
    #[ignore = "network: downloads the published release asset"]
    fn the_published_release_passes_signature_and_checksum_verification() {
        let client = build_client().expect("the HTTP client must build");
        let url = resolve_release_url(None, None);
        let body = fetch_text(&client, &url).expect("the latest release must be readable");
        let release = parse_release(&body).expect("the release must parse");
        let checksums = checksums_asset(&release).expect("the release must ship SHA256SUMS");
        let signature = signature_asset(&release).expect("the release must ship SHA256SUMS.sig");
        let appimage = appimage_asset(&release).expect("the release must ship an AppImage");

        let sums =
            fetch_text(&client, &checksums.browser_download_url).expect("SHA256SUMS must download");
        let signature = fetch_text(&client, &signature.browser_download_url)
            .expect("SHA256SUMS.sig must download");
        verify_sums_signature(&sums, &signature).expect("the published signature must verify");
        let expected =
            parse_sha256sums(&sums, &appimage.name).expect("the AppImage must be listed");

        let path = std::env::temp_dir().join(format!(
            "fin-updater-e2e-{}-{}.AppImage",
            std::process::id(),
            appimage.name
        ));
        let checked = (|| {
            download_to(&client, &appimage.browser_download_url, &path)?;
            verify_sha256_file(&path, &expected)
        })();
        let _ = fs::remove_file(&path);
        checked.expect("the published AppImage must match its checksum");
    }

    #[test]
    #[ignore = "network: downloads the published Windows installer asset"]
    fn the_published_release_passes_windows_installer_verification() {
        let client = build_client().expect("the HTTP client must build");
        let url = resolve_release_url(None, None);
        let body = fetch_text(&client, &url).expect("the latest release must be readable");
        let release = parse_release(&body).expect("the release must parse");
        let installer =
            windows_installer_asset(&release).expect("the release must ship a Windows installer");
        let expected = verified_checksum(&client, &release, &installer.name)
            .expect("the Windows installer must be listed in the signed SHA256SUMS");

        let path = std::env::temp_dir().join(format!(
            "fin-updater-windows-e2e-{}-{}",
            std::process::id(),
            installer.name
        ));
        let checked = (|| {
            download_to(&client, &installer.browser_download_url, &path)?;
            verify_sha256_file(&path, &expected)
        })();
        let _ = fs::remove_file(&path);
        checked.expect("the published Windows installer must match its signed checksum");
    }

    #[test]
    fn release_url_prefers_the_override_then_the_repo() {
        assert_eq!(
            resolve_release_url(None, None),
            "https://api.github.com/repos/artur282/fin/releases/latest"
        );
        assert_eq!(
            resolve_release_url(None, Some("someone/other")),
            "https://api.github.com/repos/someone/other/releases/latest"
        );
        assert_eq!(
            resolve_release_url(Some("https://example.test/latest"), Some("someone/other")),
            "https://example.test/latest"
        );
        assert_eq!(
            resolve_release_url(Some("   "), None),
            "https://api.github.com/repos/artur282/fin/releases/latest"
        );
    }
}
