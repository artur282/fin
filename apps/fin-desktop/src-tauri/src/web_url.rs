//! Optional remote web origin for the Fin desktop shell.
//!
//! Setting `FIN_DESKTOP_WEB_URL` makes the main window load a deployed Fin web
//! origin instead of the bundled `fin-web` assets. The supported desktop mode
//! is the origin that serves both the web app and the `/v1` API (Caddy or Vite
//! in development): the SPA, its API requests and the httpOnly refresh cookie
//! then share one origin, so no CORS change is needed.
//!
//! Unset or empty keeps the bundled assets. Invalid values are reported on
//! stderr and ignored. Logged targets never include credentials or tokens.

use tauri::{Manager, Url};

/// Environment variable that selects the remote web origin.
pub(crate) const ENV_KEY: &str = "FIN_DESKTOP_WEB_URL";
const MAIN_WINDOW_LABEL: &str = "main";

/// The page the main window displays.
#[derive(Debug, PartialEq)]
pub(crate) enum Page {
    /// The `fin-web` assets bundled in the application.
    Bundled,
    /// A remote http/https web origin.
    Remote(Url),
}

/// Loads the configured origin in the main window when one is set.
pub(crate) fn apply_main_window_url(app: &tauri::App) {
    let raw = match std::env::var(ENV_KEY) {
        Ok(raw) => raw,
        Err(std::env::VarError::NotPresent) => return,
        Err(std::env::VarError::NotUnicode(_)) => {
            eprintln!("[web] {ENV_KEY} is not valid Unicode; loading the bundled fin-web assets");
            return;
        }
    };

    match resolve_page(Some(raw.as_str())) {
        Ok(Page::Bundled) => {
            eprintln!("[web] {ENV_KEY} is empty; loading the bundled fin-web assets");
        }
        Ok(Page::Remote(url)) => navigate_main_window(app, url),
        Err(error) => eprintln!("[web] ignoring {ENV_KEY}: {error}"),
    }
}

fn navigate_main_window(app: &tauri::App, url: Url) {
    let target = display_target(&url);
    let Some(window) = app.get_webview_window(MAIN_WINDOW_LABEL) else {
        eprintln!("[web] cannot load {target}: the {MAIN_WINDOW_LABEL} window is missing");
        return;
    };
    match window.navigate(url) {
        Ok(()) => eprintln!("[web] loading {target} instead of the bundled fin-web assets"),
        Err(error) => eprintln!("[web] cannot load {target}: {error}"),
    }
}

/// Decides which page the main window loads for a configured value.
///
/// Unset or blank input keeps the bundled assets. Only absolute http and https
/// URLs with a host are accepted, and URLs embedding credentials are rejected:
/// the error strings are logged, so they never repeat the configured value.
pub(crate) fn resolve_page(raw: Option<&str>) -> Result<Page, String> {
    let Some(raw) = raw.map(str::trim).filter(|value| !value.is_empty()) else {
        return Ok(Page::Bundled);
    };
    let url = Url::parse(raw).map_err(|error| format!("not a valid absolute URL ({error})"))?;
    if !matches!(url.scheme(), "http" | "https") {
        return Err(format!(
            "scheme {:?} is not supported; only http and https URLs are accepted",
            url.scheme()
        ));
    }
    match url.host_str() {
        Some(host) if !host.is_empty() => {}
        _ => return Err("the URL has no host".to_string()),
    }
    if !url.username().is_empty() || url.password().is_some() {
        return Err("the URL must not embed credentials".to_string());
    }
    Ok(Page::Remote(url))
}

/// Formats an accepted target for stderr without credentials or tokens.
pub(crate) fn display_target(url: &Url) -> String {
    let mut target = format!("{}://", url.scheme());
    if let Some(host) = url.host_str() {
        target.push_str(host);
    }
    if let Some(port) = url.port() {
        target.push(':');
        target.push_str(&port.to_string());
    }
    target.push_str(url.path());
    target
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unset_or_blank_configuration_keeps_the_bundled_assets() {
        for raw in [None, Some(""), Some("   "), Some("\t\n ")] {
            assert_eq!(
                resolve_page(raw),
                Ok(Page::Bundled),
                "raw value must keep the bundled assets: {raw:?}"
            );
        }
    }

    #[test]
    fn http_and_https_origins_are_loaded_instead_of_the_bundled_assets() {
        let page = resolve_page(Some("https://fin.example.com")).expect("https must be accepted");
        let Page::Remote(url) = page else {
            panic!("expected a remote page, got {page:?}");
        };
        assert_eq!(url.as_str(), "https://fin.example.com/");

        let page = resolve_page(Some("  http://127.0.0.1:8080/app?mode=desktop  "))
            .expect("http must be accepted");
        let Page::Remote(url) = page else {
            panic!("expected a remote page, got {page:?}");
        };
        assert_eq!(url.scheme(), "http");
        assert_eq!(url.host_str(), Some("127.0.0.1"));
        assert_eq!(url.port(), Some(8080));
        assert_eq!(url.path(), "/app");
        assert_eq!(url.query(), Some("mode=desktop"));
    }

    #[test]
    fn non_http_schemes_are_rejected() {
        for raw in [
            "ftp://files.example.com",
            "file:///etc/passwd",
            "tauri://localhost",
            "javascript:alert(1)",
            "data:text/html,hello",
        ] {
            let error = resolve_page(Some(raw)).expect_err("non-http schemes must be rejected");
            assert!(
                error.contains("http"),
                "the rejection must name the accepted schemes, got: {error}"
            );
        }
    }

    #[test]
    fn malformed_urls_are_rejected_without_echoing_the_input() {
        for raw in ["not a url?access_token=s3cr3t", "https://"] {
            let error = resolve_page(Some(raw)).expect_err("malformed input must be rejected");
            assert!(!error.is_empty(), "a rejection must explain itself");
            assert!(
                !error.contains("s3cr3t"),
                "the rejection must not echo the input, got: {error}"
            );
        }
    }

    #[test]
    fn urls_with_embedded_credentials_are_rejected_without_echoing_them() {
        let error = resolve_page(Some("https://alice:s3cr3t@fin.example.com"))
            .expect_err("embedded credentials must be rejected");
        assert!(
            error.contains("credentials"),
            "the rejection must name the cause, got: {error}"
        );
        assert!(
            !error.contains("alice") && !error.contains("s3cr3t"),
            "the rejection must not echo the credentials, got: {error}"
        );
    }

    #[test]
    fn logged_target_drops_credentials_tokens_and_fragments() {
        let url =
            Url::parse("https://alice:s3cr3t@fin.example.com:8443/app?access_token=tok#section")
                .expect("fixture must parse");
        assert_eq!(display_target(&url), "https://fin.example.com:8443/app");

        let url = Url::parse("http://localhost:5173").expect("fixture must parse");
        assert_eq!(display_target(&url), "http://localhost:5173/");

        let url = Url::parse("http://[::1]:8080/x").expect("fixture must parse");
        assert_eq!(display_target(&url), "http://[::1]:8080/x");

        let url = Url::parse("https://fin.example.com:443").expect("fixture must parse");
        assert_eq!(display_target(&url), "https://fin.example.com/");
    }
}
