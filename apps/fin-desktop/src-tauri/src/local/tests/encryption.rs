//! SQLCipher at-rest encryption, key custody and plaintext migration.

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use rusqlite::Connection;
use serde_json::json;

use super::{TempDir, ACCOUNT_ID, CATEGORY_ID};
use crate::{
    encryption::{self, KeyringBackend},
    schema, Entity, LocalStore, LocalWriteRequest, MutationOp, ProfileMode, StoreError,
    SCHEMA_VERSION,
};

const KEY_A: &str = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
const KEY_B: &str = "ff0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
const TEST_MARKER: &str = "PlaintextMarker-9f8e7d";
const PROFILE_ID: &str = "0194f0a0-0000-7000-8000-000000000034";

struct FakeKeyring {
    state: Mutex<FakeKeyringState>,
}

struct FakeKeyringState {
    available: bool,
    secret: Option<String>,
    fail_store: bool,
    store_calls: usize,
}

impl FakeKeyring {
    fn unavailable() -> Self {
        Self::new(false, None, false)
    }

    fn available(secret: Option<&str>) -> Self {
        Self::new(true, secret, false)
    }

    fn with_store_failure(secret: Option<&str>) -> Self {
        Self::new(true, secret, true)
    }

    fn new(available: bool, secret: Option<&str>, fail_store: bool) -> Self {
        Self {
            state: Mutex::new(FakeKeyringState {
                available,
                secret: secret.map(str::to_string),
                fail_store,
                store_calls: 0,
            }),
        }
    }

    fn secret(&self) -> Option<String> {
        self.state
            .lock()
            .expect("the fake keyring lock must not poison")
            .secret
            .clone()
    }

    fn store_calls(&self) -> usize {
        self.state
            .lock()
            .expect("the fake keyring lock must not poison")
            .store_calls
    }
}

impl KeyringBackend for FakeKeyring {
    fn load(&self) -> std::result::Result<Option<String>, ()> {
        let state = self
            .state
            .lock()
            .expect("the fake keyring lock must not poison");
        if state.available {
            Ok(state.secret.clone())
        } else {
            Err(())
        }
    }

    fn store(&self, key_hex: &str) -> std::result::Result<(), ()> {
        let mut state = self
            .state
            .lock()
            .expect("the fake keyring lock must not poison");
        if !state.available || state.fail_store {
            return Err(());
        }
        state.store_calls += 1;
        state.secret = Some(key_hex.to_string());
        Ok(())
    }
}

fn open_with(
    dir: &TempDir,
    env_override: Option<&str>,
    keyring: &FakeKeyring,
) -> crate::Result<LocalStore> {
    LocalStore::open_with_keyring(&dir.db(), env_override, keyring)
}

fn seed_marker(store: &mut LocalStore, name: &str) {
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({
                "name": name,
                "type": "checking",
                "currency": "EUR",
                "institution": null,
                "opening_balance_minor": 0,
                "archived_at": null
            }),
        })
        .expect("the marker account must write");
}

fn contains(haystack: &[u8], needle: &[u8]) -> bool {
    !needle.is_empty()
        && haystack
            .windows(needle.len())
            .any(|window| window == needle)
}

fn sidecar(path: &Path, suffix: &str) -> PathBuf {
    let mut name = path.as_os_str().to_os_string();
    name.push(suffix);
    PathBuf::from(name)
}

/// Builds a current-schema plaintext database whose sidecars still hold the
/// committed rows, so migration must read the WAL and only then remove it.
fn plaintext_wal_fixture(target_db: &Path) {
    let staging = TempDir::new("plaintext-staging");
    let source = staging.db();
    let conn = Connection::open(&source).expect("the plaintext fixture must open");
    conn.execute_batch("PRAGMA journal_mode = WAL; PRAGMA wal_autocheckpoint = 0;")
        .expect("WAL must be enabled for the fixture");
    conn.execute_batch(
        "CREATE TABLE schema_migrations (
            version INTEGER PRIMARY KEY NOT NULL,
            applied_at TEXT NOT NULL
        ) STRICT;",
    )
    .expect("the migration ledger must exist");
    for (index, migration) in schema::MIGRATIONS.iter().enumerate() {
        conn.execute_batch(migration.sql)
            .expect("the current migration DDL must apply");
        conn.execute(
            "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
            rusqlite::params![
                i64::from(migration.version),
                format!("2026-12-0{}T00:00:00.000Z", index + 1)
            ],
        )
        .expect("the migration row must be recorded");
    }
    conn.execute(
        "INSERT INTO profile (id, mode, profile_id, base_currency, created_at)
         VALUES (1, 'local', ?1, 'EUR', '2026-12-01T00:00:00.000Z')",
        [PROFILE_ID],
    )
    .expect("the profile row must be writable");
    conn.execute(
        "INSERT INTO accounts
            (id, name, type, currency, version, created_at, updated_at)
         VALUES (?1, 'Migrated Account', 'checking', 'EUR', 1,
                 '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')",
        [ACCOUNT_ID],
    )
    .expect("the account row must be writable");
    conn.execute(
        "INSERT INTO categories
            (id, parent_id, name, kind, version, created_at, updated_at)
         VALUES (?1, NULL, 'Migrated Category', 'expense', 1,
                 '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')",
        [CATEGORY_ID],
    )
    .expect("the category row must be writable");

    let source_wal = sidecar(&source, "-wal");
    let source_shm = sidecar(&source, "-shm");
    assert!(source_wal.exists(), "the plaintext fixture must hold a WAL");
    assert!(
        fs::metadata(&source_wal)
            .expect("the WAL metadata must read")
            .len()
            > 0,
        "the WAL must carry committed frames"
    );
    fs::copy(&source, target_db).expect("the plaintext database must copy");
    fs::copy(&source_wal, sidecar(target_db, "-wal")).expect("the WAL must copy");
    if source_shm.exists() {
        fs::copy(&source_shm, sidecar(target_db, "-shm")).expect("the SHM must copy");
    }
    drop(conn);
}

#[test]
fn a_new_database_is_encrypted_and_contains_no_plaintext_marker() {
    let dir = TempDir::new("encrypted-new");
    let keyring = FakeKeyring::unavailable();
    {
        let mut store = open_with(&dir, None, &keyring).expect("the new store must open");
        store
            .init_local_profile("EUR")
            .expect("the local profile must initialize");
        seed_marker(&mut store, TEST_MARKER);
    }

    let bytes = fs::read(dir.db()).expect("the database file must be readable");
    assert!(bytes.len() >= 16, "a created database must have a header");
    assert_ne!(&bytes[..16], b"SQLite format 3\0");
    assert!(
        !contains(&bytes, b"SQLite format 3\0"),
        "the SQLite header must not appear anywhere in the encrypted file"
    );
    assert!(
        !contains(&bytes, TEST_MARKER.as_bytes()),
        "the ledger must not contain plaintext row data"
    );
    assert!(
        encryption::key_file_path(&dir.db()).exists(),
        "the unavailable-keyring fallback must create the key file"
    );
}

#[test]
fn an_encrypted_database_reopens_with_the_same_key_and_keeps_data() {
    let dir = TempDir::new("encrypted-reopen");
    let keyring = FakeKeyring::unavailable();
    {
        let mut store = open_with(&dir, None, &keyring).expect("open");
        store.init_local_profile("EUR").expect("profile");
        seed_marker(&mut store, TEST_MARKER);
    }
    let key_path = encryption::key_file_path(&dir.db());
    let key_before = fs::read(&key_path).expect("the key file must exist");

    {
        let store = open_with(&dir, None, &keyring).expect("reopen");
        let row = store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the marker row must survive");
        assert_eq!(row["name"], json!(TEST_MARKER));
    }
    let key_after = fs::read(&key_path).expect("the key file must remain");
    assert_eq!(key_before, key_after, "reopening must reuse the same key");
}

#[test]
fn a_wrong_key_is_typed_and_preserves_the_database_and_key_file() {
    let dir = TempDir::new("encrypted-wrong-key");
    let keyring = FakeKeyring::unavailable();
    {
        let mut store = open_with(&dir, None, &keyring).expect("open");
        store.init_local_profile("EUR").expect("profile");
        seed_marker(&mut store, TEST_MARKER);
    }
    let db_bytes = fs::read(dir.db()).expect("the database must be readable");
    let key_path = encryption::key_file_path(&dir.db());
    fs::write(&key_path, KEY_B).expect("the key file must be replaceable");

    let error = open_with(&dir, None, &keyring).expect_err("a wrong key must fail");
    assert!(
        matches!(error, StoreError::WrongDatabaseKey),
        "expected a typed wrong-key error, got {error:?}"
    );
    assert_eq!(
        fs::read(dir.db()).expect("the database must still be readable"),
        db_bytes,
        "a wrong key must not change the database file"
    );
    assert_eq!(
        fs::read(&key_path).expect("the key file must still be readable"),
        KEY_B.as_bytes(),
        "a wrong key must not rewrite the key file"
    );

    let env_error = LocalStore::open_with_keyring(&dir.db(), Some(KEY_A), &keyring)
        .expect_err("an explicit key that differs from the ledger must fail");
    assert!(
        matches!(env_error, StoreError::WrongDatabaseKey),
        "expected a typed wrong-key error from the env override, got {env_error:?}"
    );
    assert_eq!(
        fs::read(dir.db()).expect("the database must still be readable"),
        db_bytes
    );
}

#[test]
fn a_missing_key_for_an_existing_encrypted_database_is_typed_and_preserves_it() {
    let dir = TempDir::new("encrypted-missing-key");
    let keyring = FakeKeyring::unavailable();
    {
        let mut store = LocalStore::open_with_keyring(&dir.db(), Some(KEY_A), &keyring)
            .expect("open with the env override");
        store.init_local_profile("EUR").expect("profile");
        seed_marker(&mut store, TEST_MARKER);
    }
    let db_bytes = fs::read(dir.db()).expect("the database must be readable");
    let key_path = encryption::key_file_path(&dir.db());
    assert!(
        !key_path.exists(),
        "an explicit env override must not write a key file"
    );

    let error = open_with(&dir, None, &keyring).expect_err("a missing key must fail");
    assert!(
        matches!(error, StoreError::MissingDatabaseKey),
        "expected a typed missing-key error, got {error:?}"
    );
    assert_eq!(
        fs::read(dir.db()).expect("the database must still be readable"),
        db_bytes
    );
    assert!(
        !key_path.exists(),
        "a missing key must not fabricate a new key file for an encrypted ledger"
    );
}

#[test]
fn a_plaintext_database_migrates_in_place_and_keeps_schema_profile_and_rows() {
    let dir = TempDir::new("plaintext-migrate");
    plaintext_wal_fixture(&dir.db());
    let wal = sidecar(&dir.db(), "-wal");
    let shm = sidecar(&dir.db(), "-shm");
    assert!(wal.exists() && shm.exists());
    let plaintext = fs::read(dir.db()).expect("the plaintext database must read");
    assert_eq!(&plaintext[..16], b"SQLite format 3\0");
    let keyring = FakeKeyring::unavailable();

    {
        let store = open_with(&dir, None, &keyring).expect("the plaintext ledger must migrate");
        assert_eq!(
            store.schema_version().expect("schema version"),
            i64::from(SCHEMA_VERSION)
        );
        let profile = store
            .profile()
            .expect("profile")
            .expect("the profile must survive");
        assert_eq!(profile.mode, ProfileMode::Local);
        assert_eq!(profile.profile_id, PROFILE_ID);
        assert_eq!(profile.base_currency, "EUR");
        let account = store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the account row must survive");
        assert_eq!(account["name"], json!("Migrated Account"));
        let category = store
            .entity_json(Entity::Category, CATEGORY_ID)
            .expect("read")
            .expect("the category row must survive");
        assert_eq!(category["name"], json!("Migrated Category"));
    }

    assert!(!wal.exists(), "the stale plaintext WAL must be removed");
    assert!(!shm.exists(), "the stale plaintext SHM must be removed");
    let encrypted = fs::read(dir.db()).expect("the migrated database must read");
    assert_ne!(&encrypted[..16], b"SQLite format 3\0");
    assert!(
        !contains(&encrypted, b"Migrated Account"),
        "the migrated ledger must not keep plaintext rows"
    );

    let reopened = open_with(&dir, None, &keyring).expect("the migrated ledger must reopen");
    assert_eq!(
        reopened
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the account row must survive reopen")["name"],
        json!("Migrated Account")
    );
}

#[test]
fn a_malformed_key_file_is_typed_and_leaves_a_plaintext_database_untouched() {
    let dir = TempDir::new("plaintext-bad-key");
    {
        let conn = Connection::open(dir.db()).expect("the plaintext fixture must open");
        conn.execute_batch(
            "CREATE TABLE keep_me (value TEXT); INSERT INTO keep_me VALUES ('untouched');",
        )
        .expect("the plaintext fixture must write");
    }
    let db_before = fs::read(dir.db()).expect("the plaintext database must read");
    let key_path = encryption::key_file_path(&dir.db());
    fs::write(&key_path, "not-hex").expect("the malformed key file must write");
    let error = open_with(&dir, None, &FakeKeyring::unavailable())
        .expect_err("a malformed key file must fail");
    assert!(
        matches!(error, StoreError::InvalidDatabaseKey(_)),
        "expected a typed invalid-key error, got {error:?}"
    );
    assert_eq!(
        fs::read(dir.db()).expect("the plaintext database must still read"),
        db_before,
        "a failed open must leave the plaintext database untouched"
    );
    let names: Vec<String> = fs::read_dir(&dir.path)
        .expect("the temp dir must read")
        .filter_map(Result::ok)
        .map(|entry| entry.file_name().to_string_lossy().into_owned())
        .collect();
    assert!(
        names
            .iter()
            .all(|name| name == "fin.db" || name == "fin.db.key"),
        "no migration temp files may remain: {names:?}"
    );
}

#[cfg(unix)]
#[test]
fn the_key_file_fallback_is_0600_with_32_random_bytes_as_hex() {
    use std::os::unix::fs::PermissionsExt;

    let dir = TempDir::new("key-file-permissions");
    let keyring = FakeKeyring::unavailable();
    let _store = open_with(&dir, None, &keyring).expect("open");
    let key_path = encryption::key_file_path(&dir.db());
    assert_eq!(
        key_path.file_name().and_then(|name| name.to_str()),
        Some("fin.db.key")
    );
    let metadata = fs::metadata(&key_path).expect("the key file must exist");
    assert_eq!(
        metadata.permissions().mode() & 0o777,
        0o600,
        "the fallback key file must be owner read/write only"
    );
    let contents = fs::read_to_string(&key_path).expect("the key file must be readable");
    assert_eq!(contents.len(), 64, "the key file must hold 32 bytes as hex");
    assert!(
        contents
            .chars()
            .all(|character| character.is_ascii_digit() || ('a'..='f').contains(&character)),
        "the key file must be lowercase hex: {contents}"
    );
    assert_ne!(contents, "0".repeat(64));
}

#[test]
fn an_explicit_env_override_wins_without_writing_key_sources() {
    let dir = TempDir::new("key-env-override");
    let keyring = FakeKeyring::available(None);
    {
        let mut store = LocalStore::open_with_keyring(&dir.db(), Some(KEY_A), &keyring)
            .expect("open with the env override");
        store.init_local_profile("EUR").expect("profile");
        seed_marker(&mut store, TEST_MARKER);
    }
    assert!(
        !encryption::key_file_path(&dir.db()).exists(),
        "the env override must not write a key file"
    );
    assert_eq!(
        keyring.secret(),
        None,
        "the env override must not write the keyring"
    );
    assert_eq!(keyring.store_calls(), 0);

    let store = LocalStore::open_with_keyring(&dir.db(), Some(KEY_A), &keyring)
        .expect("reopen with the same env override");
    assert_eq!(
        store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the row must survive")["name"],
        json!(TEST_MARKER)
    );

    let error = LocalStore::open_with_keyring(&dir.db(), Some(KEY_B), &keyring)
        .expect_err("a different env key must fail");
    assert!(matches!(error, StoreError::WrongDatabaseKey), "{error:?}");

    let error = LocalStore::open_with_keyring(&dir.db(), Some("abc"), &keyring)
        .expect_err("a malformed env key must fail");
    assert!(
        matches!(error, StoreError::InvalidDatabaseKey(_)),
        "{error:?}"
    );
}

#[test]
fn the_os_keyring_is_preferred_and_generates_a_key_when_empty() {
    let dir = TempDir::new("key-keyring-preferred");
    let keyring = FakeKeyring::available(None);
    {
        let mut store = open_with(&dir, None, &keyring).expect("open");
        store.init_local_profile("EUR").expect("profile");
        seed_marker(&mut store, TEST_MARKER);
    }
    let stored = keyring.secret().expect("the keyring must hold the new key");
    assert_eq!(stored.len(), 64);
    assert!(
        !encryption::key_file_path(&dir.db()).exists(),
        "the keyring must be preferred over the key file fallback"
    );
    assert_eq!(keyring.store_calls(), 1);

    let store = open_with(&dir, None, &keyring).expect("reopen from the keyring");
    assert_eq!(
        store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the row must survive")["name"],
        json!(TEST_MARKER)
    );
    assert_eq!(
        keyring.store_calls(),
        1,
        "reopening with an existing keyring entry must not store again"
    );
}

#[test]
fn an_existing_key_file_is_imported_into_an_available_keyring() {
    let dir = TempDir::new("key-file-adopt");
    {
        let mut store = open_with(&dir, None, &FakeKeyring::unavailable()).expect("file fallback");
        store.init_local_profile("EUR").expect("profile");
        seed_marker(&mut store, TEST_MARKER);
    }
    let key_path = encryption::key_file_path(&dir.db());
    let file_key = fs::read_to_string(&key_path).expect("the key file must exist");
    let keyring = FakeKeyring::available(None);

    {
        let store = open_with(&dir, None, &keyring).expect("the key file must be adopted");
        assert_eq!(
            store
                .entity_json(Entity::Account, ACCOUNT_ID)
                .expect("read")
                .expect("the row must survive")["name"],
            json!(TEST_MARKER)
        );
    }
    assert_eq!(
        keyring.secret().as_deref(),
        Some(file_key.as_str()),
        "the existing key must be imported without switching"
    );
    assert_eq!(keyring.store_calls(), 1);
    assert_eq!(
        fs::read_to_string(&key_path).expect("the key file must remain"),
        file_key
    );
}

#[test]
fn keyring_and_key_file_conflicts_are_typed_and_never_switch_keys() {
    let dir = TempDir::new("key-conflict");
    {
        let mut store = open_with(&dir, None, &FakeKeyring::unavailable()).expect("file fallback");
        store.init_local_profile("EUR").expect("profile");
        seed_marker(&mut store, TEST_MARKER);
    }
    let key_path = encryption::key_file_path(&dir.db());
    let file_key = fs::read_to_string(&key_path).expect("the key file must exist");
    let db_bytes = fs::read(dir.db()).expect("the database must read");
    let keyring = FakeKeyring::available(Some(KEY_B));

    let error = open_with(&dir, None, &keyring).expect_err("a conflict must fail");
    assert!(
        matches!(error, StoreError::KeySourceConflict),
        "expected a typed key-source conflict, got {error:?}"
    );
    assert_eq!(
        fs::read_to_string(&key_path).expect("the key file must remain"),
        file_key
    );
    assert_eq!(keyring.secret().as_deref(), Some(KEY_B));
    assert_eq!(keyring.store_calls(), 0);
    assert_eq!(
        fs::read(dir.db()).expect("the database must remain"),
        db_bytes
    );
}

#[test]
fn a_keyring_store_failure_falls_back_to_the_key_file() {
    let dir = TempDir::new("key-keyring-store-failure");
    let keyring = FakeKeyring::with_store_failure(None);
    let _store = open_with(&dir, None, &keyring).expect("open with the file fallback");
    assert!(
        encryption::key_file_path(&dir.db()).exists(),
        "the fallback key file must be written when the keyring refuses the key"
    );
    assert_eq!(keyring.secret(), None);
}

#[test]
fn a_backup_round_trips_through_the_encrypted_connection() {
    let source = TempDir::new("encrypted-backup-source");
    let mut source_store = open_with(&source, None, &FakeKeyring::unavailable()).expect("open");
    source_store
        .init_local_profile("EUR")
        .expect("source profile");
    seed_marker(&mut source_store, "Encrypted Account");
    let export = source_store
        .export_backup("0.1.3")
        .expect("the export must succeed");
    let contents = serde_json::to_string(&export.document).expect("the document must encode");

    let target = TempDir::new("encrypted-backup-target");
    let mut target_store = open_with(&target, None, &FakeKeyring::unavailable()).expect("open");
    target_store
        .init_local_profile("EUR")
        .expect("target profile");
    let preview = target_store
        .preview_backup(&contents)
        .expect("the preview must accept the export");
    let report = target_store
        .restore_backup(&contents)
        .expect("the restore must succeed");
    assert_eq!(report.counts, preview.counts);
    let restored = target_store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the marker account must restore");
    assert_eq!(restored["name"], json!("Encrypted Account"));
}
