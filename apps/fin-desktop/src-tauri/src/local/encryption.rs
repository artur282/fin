//! Database encryption key custody and SQLCipher open/migration helpers.
//!
//! The desktop ledger is always opened as a SQLCipher database. Key custody
//! follows a fixed order documented in `apps/fin-desktop/README.md`:
//!
//! 1. `FIN_DESKTOP_DB_KEY` (64 hex characters) explicit override; it wins and
//!    does not write the keyring or a key file.
//! 2. The OS keyring entry `fin-desktop` / `database-key` when available.
//! 3. The per-database `<db>.key` file (32 random bytes as hex, mode 0600 on
//!    Unix), written atomically.
//!
//! When the keyring and key file both hold a key they must match; a mismatch is
//! a typed `KeySourceConflict` and neither source is modified. An available
//! keyring with no entry adopts an existing key file instead of generating a
//! new key, and a keyring write failure falls back to the key file.

use std::fmt;
use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use rusqlite::Connection;

use super::{Result, StoreError};

/// The environment variable that overrides the database key (64 hex characters).
pub const DB_KEY_ENV: &str = "FIN_DESKTOP_DB_KEY";

/// The OS keyring service name shared with Fin desktop credentials.
pub const DB_KEYRING_SERVICE: &str = "fin-desktop";

/// The keyring account name that holds the database encryption key.
pub const DB_KEYRING_USERNAME: &str = "database-key";

/// The length of the database encryption key in bytes.
const KEY_BYTES: usize = 32;

/// The plaintext SQLite file header, used to detect a legacy ledger.
const SQLITE_HEADER: &[u8; 16] = b"SQLite format 3\0";

static NEXT_TEMP: AtomicU64 = AtomicU64::new(0);

/// The OS keyring abstraction so key custody can be tested deterministically.
pub(crate) trait KeyringBackend {
    /// Returns the stored key as hex, `None` when no entry exists, or an error
    /// when the keyring is unavailable.
    fn load(&self) -> std::result::Result<Option<String>, ()>;

    /// Stores the key hex, or returns an error when the keyring is unavailable.
    fn store(&self, key_hex: &str) -> std::result::Result<(), ()>;
}

/// The runtime OS keyring backend.
pub(crate) struct OsKeyring;

impl KeyringBackend for OsKeyring {
    fn load(&self) -> std::result::Result<Option<String>, ()> {
        let entry = keyring::Entry::new(DB_KEYRING_SERVICE, DB_KEYRING_USERNAME).map_err(|_| ())?;
        match entry.get_password() {
            Ok(secret) => Ok(Some(secret)),
            Err(keyring::Error::NoEntry) => Ok(None),
            Err(_) => Err(()),
        }
    }

    fn store(&self, key_hex: &str) -> std::result::Result<(), ()> {
        let entry = keyring::Entry::new(DB_KEYRING_SERVICE, DB_KEYRING_USERNAME).map_err(|_| ())?;
        entry.set_password(key_hex).map_err(|_| ())
    }
}

/// The sibling key file that holds the fallback key: `<db>.key`.
pub(crate) fn key_file_path(db_path: &Path) -> PathBuf {
    let mut name = db_path.as_os_str().to_os_string();
    name.push(".key");
    PathBuf::from(name)
}

/// A resolved 32-byte database key. `Debug` never renders the key material.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) struct DatabaseKey([u8; KEY_BYTES]);

impl fmt::Debug for DatabaseKey {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str("DatabaseKey(<redacted>)")
    }
}

impl DatabaseKey {
    /// Parses exactly 64 hex characters into a 32-byte key.
    fn parse(value: &str) -> std::result::Result<Self, ()> {
        let trimmed = value.trim();
        if trimmed.len() != KEY_BYTES * 2 {
            return Err(());
        }
        let bytes = trimmed.as_bytes();
        let mut key = [0u8; KEY_BYTES];
        for (index, byte) in key.iter_mut().enumerate() {
            let high = hex_nibble(bytes[index * 2]).ok_or(())?;
            let low = hex_nibble(bytes[index * 2 + 1]).ok_or(())?;
            *byte = (high << 4) | low;
        }
        Ok(Self(key))
    }

    /// Generates a new random 32-byte key with the OS CSPRNG.
    fn generate() -> Result<Self> {
        let rng = ring::rand::SystemRandom::new();
        let mut key = [0u8; KEY_BYTES];
        ring::rand::SecureRandom::fill(&rng, &mut key).map_err(|_| {
            StoreError::KeyStorage("the random database key could not be generated".to_string())
        })?;
        Ok(Self(key))
    }

    /// Lowercase hex, 64 characters.
    fn to_hex(self) -> String {
        const HEX: &[u8; 16] = b"0123456789abcdef";
        let mut output = String::with_capacity(KEY_BYTES * 2);
        for byte in self.0 {
            output.push(HEX[(byte >> 4) as usize] as char);
            output.push(HEX[(byte & 0x0f) as usize] as char);
        }
        output
    }

    /// The SQLCipher raw-key literal `x'<hex>'`.
    fn raw_key_spec(self) -> String {
        format!("x'{}'", self.to_hex())
    }
}

fn hex_nibble(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

/// Resolves the database key from the documented custody order.
///
/// `allow_create` is false for an existing encrypted ledger: a missing key
/// returns `MissingDatabaseKey` instead of generating a key that cannot open
/// the file. For a new or plaintext ledger a new key is generated and stored.
pub(crate) fn resolve_key(
    db_path: &Path,
    allow_create: bool,
    env_override: Option<&str>,
    keyring: &dyn KeyringBackend,
) -> Result<DatabaseKey> {
    if let Some(value) = env_override {
        return DatabaseKey::parse(value).map_err(|_| {
            StoreError::InvalidDatabaseKey(format!(
                "{DB_KEY_ENV} must contain exactly 64 hexadecimal characters"
            ))
        });
    }

    let file_key = read_key_file(db_path)?;
    match keyring.load() {
        Ok(Some(secret)) => {
            let keyring_key = DatabaseKey::parse(&secret).map_err(|_| {
                StoreError::InvalidDatabaseKey(
                    "the OS keyring database key entry must contain exactly 64 hexadecimal characters"
                        .to_string(),
                )
            })?;
            if let Some(file_key) = file_key {
                if file_key != keyring_key {
                    return Err(StoreError::KeySourceConflict);
                }
            }
            Ok(keyring_key)
        }
        Ok(None) => {
            if let Some(file_key) = file_key {
                // Adopt the existing key into the preferred store without
                // changing it. A failed keyring write keeps the file usable.
                let _ = keyring.store(&file_key.to_hex());
                Ok(file_key)
            } else if allow_create {
                let key = DatabaseKey::generate()?;
                match keyring.store(&key.to_hex()) {
                    Ok(()) => Ok(key),
                    Err(()) => {
                        write_key_file(db_path, &key)?;
                        Ok(key)
                    }
                }
            } else {
                Err(StoreError::MissingDatabaseKey)
            }
        }
        Err(()) => {
            if let Some(file_key) = file_key {
                Ok(file_key)
            } else if allow_create {
                let key = DatabaseKey::generate()?;
                write_key_file(db_path, &key)?;
                Ok(key)
            } else {
                Err(StoreError::MissingDatabaseKey)
            }
        }
    }
}

fn read_key_file(db_path: &Path) -> Result<Option<DatabaseKey>> {
    let path = key_file_path(db_path);
    let bytes = match fs::read(&path) {
        Ok(bytes) => bytes,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(error) => {
            return Err(StoreError::KeyStorage(format!(
                "the database key file could not be read: {error}"
            )))
        }
    };
    let text = std::str::from_utf8(&bytes).map_err(|_| {
        StoreError::InvalidDatabaseKey(
            "the database key file must contain exactly 64 hexadecimal characters".to_string(),
        )
    })?;
    DatabaseKey::parse(text).map(Some).map_err(|_| {
        StoreError::InvalidDatabaseKey(
            "the database key file must contain exactly 64 hexadecimal characters".to_string(),
        )
    })
}

fn write_key_file(db_path: &Path, key: &DatabaseKey) -> Result<()> {
    let path = key_file_path(db_path);
    let parent = path.parent().unwrap_or_else(|| Path::new(""));
    let file_name = path
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or("fin.db.key");
    let temp_path = parent.join(format!(
        ".{file_name}.tmp-{}-{}",
        std::process::id(),
        NEXT_TEMP.fetch_add(1, Ordering::Relaxed)
    ));
    let hex = key.to_hex();
    let write_result = (|| -> std::io::Result<()> {
        let mut options = fs::OpenOptions::new();
        options.write(true).create_new(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let mut file = options.open(&temp_path)?;
        file.write_all(hex.as_bytes())?;
        file.sync_all()?;
        Ok(())
    })();
    if let Err(error) = write_result {
        let _ = fs::remove_file(&temp_path);
        return Err(StoreError::KeyStorage(format!(
            "the database key file could not be written: {error}"
        )));
    }
    if let Err(error) = fs::rename(&temp_path, &path) {
        let _ = fs::remove_file(&temp_path);
        return Err(StoreError::KeyStorage(format!(
            "the database key file could not be installed: {error}"
        )));
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(&path, fs::Permissions::from_mode(0o600));
    }
    Ok(())
}

/// How the database file looks before opening it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum DatabaseState {
    /// The file is missing or empty: a new encrypted ledger is created.
    New,
    /// The file starts with the plaintext SQLite header: migrate in place.
    Plaintext,
    /// The file is an existing (or unrecognized) non-plaintext ledger.
    Encrypted,
}

fn inspect_database(path: &Path) -> Result<DatabaseState> {
    let metadata = match fs::metadata(path) {
        Ok(metadata) => metadata,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            return Ok(DatabaseState::New)
        }
        Err(error) => return Err(StoreError::Io(error)),
    };
    if metadata.len() == 0 {
        return Ok(DatabaseState::New);
    }
    let mut file = fs::File::open(path)?;
    let mut header = [0u8; 16];
    let mut read = 0;
    while read < header.len() {
        match file.read(&mut header[read..]) {
            Ok(0) => break,
            Ok(count) => read += count,
            Err(error) if error.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(error) => return Err(StoreError::Io(error)),
        }
    }
    if read == header.len() && &header == SQLITE_HEADER {
        Ok(DatabaseState::Plaintext)
    } else {
        Ok(DatabaseState::Encrypted)
    }
}

/// Opens the ledger as SQLCipher, migrating a legacy plaintext file first.
pub(crate) fn open_encrypted_connection(
    path: &Path,
    env_override: Option<&str>,
    keyring: &dyn KeyringBackend,
) -> Result<Connection> {
    let state = inspect_database(path)?;
    let allow_create = state != DatabaseState::Encrypted;
    let key = resolve_key(path, allow_create, env_override, keyring)?;
    if state == DatabaseState::Plaintext {
        migrate_plaintext(path, &key)?;
    }
    let conn = Connection::open(path)?;
    apply_key(&conn, &key)?;
    validate_key(&conn)?;
    Ok(conn)
}

fn apply_key(conn: &Connection, key: &DatabaseKey) -> Result<()> {
    let raw_key = key.raw_key_spec();
    conn.key(None::<&str>, raw_key.as_bytes(), false)?;
    Ok(())
}

fn validate_key(conn: &Connection) -> Result<()> {
    match conn.query_row("SELECT COUNT(*) FROM sqlite_master", [], |row| {
        row.get::<_, i64>(0)
    }) {
        Ok(_) => Ok(()),
        Err(error) => Err(map_key_error(error)),
    }
}

fn map_key_error(error: rusqlite::Error) -> StoreError {
    match &error {
        rusqlite::Error::SqliteFailure(code, message)
            if code.code == rusqlite::ErrorCode::NotADatabase
                || message
                    .as_deref()
                    .is_some_and(|message| message.contains("not a database")) =>
        {
            StoreError::WrongDatabaseKey
        }
        _ => StoreError::Sqlite(error),
    }
}

fn sql_string_literal(path: &Path) -> Result<String> {
    let text = path.to_str().ok_or_else(|| {
        StoreError::KeyStorage("the database path is not valid UTF-8".to_string())
    })?;
    Ok(text.replace('\'', "''"))
}

fn sidecar(path: &Path, suffix: &str) -> PathBuf {
    let mut name = path.as_os_str().to_os_string();
    name.push(suffix);
    PathBuf::from(name)
}

fn cleanup_sqlite_files(path: &Path) {
    let _ = fs::remove_file(path);
    for suffix in ["-wal", "-shm", "-journal"] {
        let _ = fs::remove_file(sidecar(path, suffix));
    }
}

/// Migrates an existing plaintext ledger to SQLCipher in place.
///
/// The work happens on a hidden copy next to the ledger so a failed export or
/// verification leaves the original plaintext files byte-for-byte untouched.
/// The original `-wal`/`-shm` sidecars are moved aside only after the encrypted
/// copy verified, replaced atomically, and removed after the swap succeeds.
fn migrate_plaintext(path: &Path, key: &DatabaseKey) -> Result<()> {
    let parent = path.parent().unwrap_or_else(|| Path::new(""));
    let file_name = path
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or("fin.db");
    let unique = format!(
        "{}-{}",
        std::process::id(),
        NEXT_TEMP.fetch_add(1, Ordering::Relaxed)
    );
    let working = parent.join(format!(".{file_name}.migrating-plain-{unique}"));
    let encrypted = parent.join(format!(".{file_name}.migrating-encrypted-{unique}.tmp"));

    let result = migrate_plaintext_work(path, &working, &encrypted, key);
    cleanup_sqlite_files(&working);
    cleanup_sqlite_files(&encrypted);
    result
}

fn migrate_plaintext_work(
    path: &Path,
    working: &Path,
    encrypted: &Path,
    key: &DatabaseKey,
) -> Result<()> {
    fs::copy(path, working)?;
    for suffix in ["-wal", "-journal"] {
        let source = sidecar(path, suffix);
        match fs::metadata(&source) {
            Ok(_) => {
                fs::copy(&source, sidecar(working, suffix))?;
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(error) => return Err(StoreError::Io(error)),
        }
    }

    {
        let conn = Connection::open(working)?;
        let target = sql_string_literal(encrypted)?;
        let attach = format!(
            "ATTACH DATABASE '{}' AS encrypted KEY \"{}\";",
            target,
            key.raw_key_spec()
        );
        conn.execute_batch(&attach)?;
        conn.query_row("SELECT sqlcipher_export('encrypted')", [], |row| {
            row.get::<_, Option<i64>>(0)
        })?;
        conn.execute_batch("DETACH DATABASE encrypted;")?;
    }

    verify_encrypted(encrypted, key)?;

    let stale_wal = sidecar(working, "-stale-wal");
    let stale_shm = sidecar(working, "-stale-shm");
    let mut moved: Vec<(PathBuf, PathBuf)> = Vec::new();
    let mut sidecar_error: Option<StoreError> = None;
    for (suffix, backup) in [("-wal", &stale_wal), ("-shm", &stale_shm)] {
        let source = sidecar(path, suffix);
        match fs::rename(&source, backup) {
            Ok(()) => moved.push((source, backup.clone())),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(error) => {
                sidecar_error = Some(StoreError::Io(error));
                break;
            }
        }
    }
    if let Some(error) = sidecar_error {
        for (source, backup) in moved {
            let _ = fs::rename(backup, source);
        }
        return Err(error);
    }
    if let Err(error) = fs::rename(encrypted, path) {
        for (source, backup) in moved {
            let _ = fs::rename(backup, source);
        }
        return Err(StoreError::Io(error));
    }
    for (_source, backup) in moved {
        let _ = fs::remove_file(backup);
    }
    Ok(())
}

#[cfg(test)]
pub(crate) fn test_open_encrypted(path: &Path) -> Connection {
    let hex = std::env::var(DB_KEY_ENV).expect("tests must set the database key override");
    let key = DatabaseKey::parse(&hex).expect("the test key must be 64 hex characters");
    let conn = Connection::open(path).expect("the encrypted fixture must open");
    apply_key(&conn, &key).expect("the test key must apply");
    validate_key(&conn).expect("the test key must unlock the fixture");
    conn
}

fn verify_encrypted(path: &Path, key: &DatabaseKey) -> Result<()> {
    let conn = Connection::open(path)?;
    apply_key(&conn, key)?;
    validate_key(&conn)?;
    let integrity: String = conn.query_row("PRAGMA integrity_check", [], |row| row.get(0))?;
    if integrity != "ok" {
        return Err(StoreError::KeyStorage(format!(
            "the encrypted ledger failed its integrity check: {integrity}"
        )));
    }
    Ok(())
}
