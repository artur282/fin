//! The device profile, the local seed and adopting server data.

use serde_json::json;

use crate::schema;

use super::{account_payload, inspect_connection, TempDir, ACCOUNT_ID};
use crate::{
    BootstrapSnapshot, Entity, LocalStore, LocalWriteRequest, MutationOp, ProfileMode, StoreError,
    DEFAULT_BASE_CURRENCY,
};

fn init(dir: &TempDir) -> LocalStore {
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .init_local_profile(DEFAULT_BASE_CURRENCY)
        .expect("the local profile must initialize");
    store
}

fn category_rows(store: &LocalStore) -> Vec<serde_json::Value> {
    store.list_active(Entity::Category).expect("categories")
}

#[test]
fn a_fresh_database_has_no_profile_and_no_seed() {
    let dir = TempDir::new("profile-fresh");
    let store = LocalStore::open(dir.db()).expect("open");

    assert_eq!(store.profile().expect("profile read"), None);
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 0);
    assert_eq!(store.count_active(Entity::Category).expect("categories"), 0);
    assert_eq!(store.pending_count().expect("pending"), 0);
}

#[test]
fn initializing_a_local_profile_seeds_the_starter_ledger_once() {
    let dir = TempDir::new("profile-init");
    let mut store = LocalStore::open(dir.db()).expect("open");

    let profile = store
        .init_local_profile(DEFAULT_BASE_CURRENCY)
        .expect("the local profile must initialize");
    assert_eq!(profile.mode, ProfileMode::Local);
    assert_eq!(profile.base_currency, "EUR");
    assert_eq!(
        uuid::Uuid::parse_str(&profile.profile_id)
            .expect("the profile id must be a UUID")
            .get_version_num(),
        7,
        "the profile id is a UUIDv7"
    );
    assert!(!profile.created_at.is_empty());

    let accounts = store.list_active(Entity::Account).expect("accounts");
    assert_eq!(accounts.len(), 1, "the seed creates exactly one account");
    assert_eq!(accounts[0]["name"], json!("Cash"));
    assert_eq!(accounts[0]["type"], json!("cash"));
    assert_eq!(accounts[0]["currency"], json!("EUR"));
    assert_eq!(accounts[0]["opening_balance_minor"], json!(0));
    assert_eq!(accounts[0]["archived_at"], serde_json::Value::Null);

    let categories = category_rows(&store);
    let labels: Vec<(&str, &str)> = categories
        .iter()
        .map(|row| {
            (
                row["name"].as_str().expect("a seed category has a name"),
                row["kind"].as_str().expect("a seed category has a kind"),
            )
        })
        .collect();
    assert_eq!(
        labels,
        vec![
            ("Salary", "income"),
            ("Rent", "expense"),
            ("Groceries", "expense"),
            ("Transport", "expense"),
            ("Utilities", "expense"),
            ("Entertainment", "expense"),
            ("Transfer", "transfer"),
        ],
        "the seed creates the seven categories from the feature spec"
    );
    assert!(
        categories.iter().all(|row| row["parent_id"].is_null()),
        "the seed categories are flat"
    );

    assert_eq!(
        store.pending_count().expect("pending"),
        8,
        "each seed row is a normal local create queued once"
    );

    let again = store
        .init_local_profile("USD")
        .expect("a second init must be a no-op");
    assert_eq!(again, profile, "the existing profile comes back unchanged");
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
    assert_eq!(category_rows(&store).len(), 7);
    assert_eq!(
        store.pending_count().expect("pending"),
        8,
        "a second init never queues the seed twice"
    );
}

#[test]
fn initializing_does_not_seed_an_existing_ledger() {
    let dir = TempDir::new("profile-existing");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({
                "name": "Existing",
                "type": "checking",
                "currency": "EUR",
                "opening_balance_minor": 0
            }),
        })
        .expect("the existing account must write");

    let profile = store
        .init_local_profile(DEFAULT_BASE_CURRENCY)
        .expect("init");
    assert_eq!(profile.mode, ProfileMode::Local);
    assert_eq!(
        store.count_active(Entity::Account).expect("accounts"),
        1,
        "an existing ledger is never seeded"
    );
    assert_eq!(category_rows(&store).len(), 0);
    assert_eq!(store.pending_count().expect("pending"), 1);
}

#[test]
fn the_base_currency_is_normalized_and_validated() {
    let dir = TempDir::new("profile-currency");
    let mut store = LocalStore::open(dir.db()).expect("open");

    let profile = store.init_local_profile(" usd ").expect("lowercase input");
    assert_eq!(profile.base_currency, "USD");

    let error = store
        .set_base_currency("US")
        .expect_err("a two-letter code must be rejected");
    assert!(
        matches!(error, StoreError::InvalidPayload(_)),
        "unexpected error: {error:?}"
    );
    assert!(error.to_string().contains("3-10 character uppercase code"));
    assert_eq!(
        store
            .profile()
            .expect("profile")
            .expect("profile")
            .base_currency,
        "USD",
        "a rejected value must not change the profile"
    );

    let error = store
        .init_local_profile("US")
        .expect_err("a two-letter code must be rejected");
    assert!(matches!(error, StoreError::InvalidPayload(_)));

    let wide = store.init_local_profile("usdc").expect("a wide code is accepted");
    assert_eq!(wide.base_currency, "USD", "an existing profile keeps its currency");
}

#[test]
fn setting_the_base_currency_requires_a_profile_then_updates_it() {
    let dir = TempDir::new("profile-set-currency");
    let mut store = LocalStore::open(dir.db()).expect("open");

    let error = store
        .set_base_currency("USD")
        .expect_err("there is nothing to update before a profile exists");
    assert!(
        matches!(error, StoreError::NoProfile),
        "unexpected error: {error:?}"
    );

    store
        .init_local_profile(DEFAULT_BASE_CURRENCY)
        .expect("init");
    let updated = store.set_base_currency("gbp").expect("update");
    assert_eq!(updated.base_currency, "GBP");
    assert_eq!(updated.mode, ProfileMode::Local);
    assert_eq!(
        store
            .profile()
            .expect("profile")
            .expect("profile")
            .base_currency,
        "GBP"
    );
}

#[test]
fn an_existing_bootstrapped_install_is_a_server_profile() {
    let dir = TempDir::new("profile-server");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .replace_from_bootstrap(&BootstrapSnapshot {
            accounts: vec![account_payload("Everyday")],
            last_seq: 9,
            ..BootstrapSnapshot::default()
        })
        .expect("bootstrap");

    let profile = store
        .profile()
        .expect("profile read")
        .expect("a bootstrapped install is a server profile");
    assert_eq!(profile.mode, ProfileMode::Server);
    assert_eq!(profile.base_currency, DEFAULT_BASE_CURRENCY);
    let first_id = profile.profile_id.clone();

    let again = store
        .profile()
        .expect("profile read")
        .expect("the server profile stays");
    assert_eq!(again.profile_id, first_id, "the profile id is stable");
    assert_eq!(
        store.count_active(Entity::Account).expect("accounts"),
        1,
        "resolving the profile never touches the mirror"
    );
    assert_eq!(store.pending_count().expect("pending"), 0);
}

#[test]
fn adopting_a_server_snapshot_replaces_the_ledger_and_flips_the_profile() {
    let dir = TempDir::new("profile-adopt");
    let store = init(&dir);
    let local = store.profile().expect("profile").expect("profile");
    drop(store);

    let mut store = LocalStore::open(dir.db()).expect("reopen");
    let adopted = store
        .adopt_server_snapshot(&BootstrapSnapshot {
            accounts: vec![json!({
                "id": "0194f0a0-0000-7000-8000-0000000000f1",
                "name": "Server checking",
                "type": "checking",
                "currency": "EUR",
                "institution": null,
                "opening_balance_minor": 0,
                "archived_at": null,
                "version": 4,
                "created_at": "2026-12-01T00:00:00.000Z",
                "updated_at": "2026-12-01T00:00:00.000Z",
                "deleted_at": null
            })],
            last_seq: 12,
            ..BootstrapSnapshot::default()
        })
        .expect("the server snapshot must be adopted");

    assert_eq!(adopted.mode, ProfileMode::Server);
    assert_eq!(
        adopted.profile_id, local.profile_id,
        "switching to server mode keeps the device profile identity"
    );
    assert_eq!(adopted.base_currency, DEFAULT_BASE_CURRENCY);

    let accounts = store.list_active(Entity::Account).expect("accounts");
    assert_eq!(accounts.len(), 1);
    assert_eq!(accounts[0]["name"], json!("Server checking"));
    assert_eq!(
        category_rows(&store).len(),
        0,
        "the local seed categories are gone"
    );
    assert_eq!(store.pending_count().expect("pending"), 0);
    assert_eq!(store.conflict_count().expect("conflicts"), 0);
    assert_eq!(store.last_seq().expect("cursor"), 12);
    assert!(store.bootstrap_done().expect("bootstrap marker"));
    assert_eq!(
        store.profile().expect("profile").expect("profile").mode,
        ProfileMode::Server
    );
}

#[test]
fn a_snapshot_the_mirror_rejects_leaves_the_local_ledger_intact() {
    let dir = TempDir::new("profile-adopt-fail");
    let mut store = init(&dir);
    let before = store.profile().expect("profile").expect("profile");

    let orphan = json!({
        "id": "0194f0a0-0000-7000-8000-0000000000f2",
        "account_id": "0194f0a0-0000-7000-8000-0000000000ff",
        "date": "2026-12-01",
        "amount_minor": -100,
        "currency": "EUR",
        "counterparty": null,
        "description": null,
        "category_id": null,
        "notes": null,
        "source": "manual",
        "external_id": null,
        "version": 1,
        "created_at": "2026-12-01T00:00:00.000Z",
        "updated_at": "2026-12-01T00:00:00.000Z",
        "deleted_at": null
    });
    let error = store
        .adopt_server_snapshot(&BootstrapSnapshot {
            transactions: vec![orphan],
            last_seq: 3,
            ..BootstrapSnapshot::default()
        })
        .expect_err("a transaction without its account must fail");
    assert!(
        matches!(error, StoreError::Sqlite(_)),
        "unexpected error: {error:?}"
    );

    assert_eq!(
        store.profile().expect("profile").expect("profile"),
        before,
        "the profile stays local"
    );
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
    assert_eq!(category_rows(&store).len(), 7);
    assert_eq!(store.pending_count().expect("pending"), 8);
    assert_eq!(store.last_seq().expect("cursor"), 0);
    assert!(!store.bootstrap_done().expect("bootstrap marker"));
}
#[test]
fn adopting_a_server_snapshot_clears_local_fx_rates_and_adopts_server_ones() {
    let dir = TempDir::new("profile-adopt-fx");
    let mut store = init(&dir);
    let entity: Entity = "fx_rate".parse().expect("fx_rate entity");
    let local_id = "0194f0a0-0000-7000-8000-0000000000d1";
    let server_id = "0194f0a0-0000-7000-8000-0000000000d2";
    store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Create,
            entity_id: local_id.to_string(),
            payload: json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1_085_000_i64
            }),
        })
        .expect("the local fx rate must write");

    let adopted = store
        .adopt_server_snapshot(&BootstrapSnapshot {
            fx_rates: vec![json!({
                "id": server_id,
                "from_currency": "USD",
                "to_currency": "GBP",
                "rate_date": "2026-12-02",
                "rate_micros": 850_000_i64,
                "version": 3,
                "created_at": "2026-12-02T00:00:00.000Z",
                "updated_at": "2026-12-02T00:00:00.000Z",
                "deleted_at": null
            })],
            last_seq: 4,
            ..BootstrapSnapshot::default()
        })
        .expect("the server snapshot must be adopted");
    assert_eq!(adopted.mode, ProfileMode::Server);
    assert_eq!(store.count_active(entity).expect("fx_rates"), 1);
    assert!(store.entity_json(entity, local_id).expect("read").is_none());
    let row = store
        .entity_json(entity, server_id)
        .expect("read")
        .expect("the server fx rate must be adopted");
    assert_eq!(row["from_currency"], json!("USD"));
    assert_eq!(row["version"], json!(3));
    assert_eq!(store.pending_count().expect("pending"), 0);
}

#[test]
fn an_existing_fx_rate_counts_as_an_existing_ledger() {
    let dir = TempDir::new("profile-existing-fx");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let entity: Entity = "fx_rate".parse().expect("fx_rate entity");
    store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Create,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1_085_000_i64
            }),
        })
        .expect("the fx rate must write");
    let profile = store
        .init_local_profile(DEFAULT_BASE_CURRENCY)
        .expect("init");
    assert_eq!(profile.mode, ProfileMode::Local);
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 0);
    assert_eq!(category_rows(&store).len(), 0);
    assert_eq!(store.count_active(entity).expect("fx_rates"), 1);
    assert_eq!(store.pending_count().expect("pending"), 1);
}

#[test]
fn an_install_upgraded_from_the_server_only_build_is_a_server_profile() {
    let dir = TempDir::new("profile-upgrade");
    {
        let conn = inspect_connection(&dir.db());
        conn.execute_batch(
            "CREATE TABLE schema_migrations (
                version INTEGER PRIMARY KEY NOT NULL,
                applied_at TEXT NOT NULL
            ) STRICT;",
        )
        .expect("the migration ledger must exist");
        conn.execute_batch(schema::MIGRATIONS[0].sql)
            .expect("the version one DDL must apply");
        conn.execute_batch(schema::MIGRATIONS[1].sql)
            .expect("the version two DDL must apply");
        conn.execute(
            "INSERT INTO schema_migrations (version, applied_at)
             VALUES (1, '2026-12-01T00:00:00.000Z'), (2, '2026-12-12T00:00:00.000Z')",
            [],
        )
        .expect("the applied migrations must be recorded");
        conn.execute(
            "INSERT INTO accounts
                (id, name, type, currency, version, created_at, updated_at)
             VALUES (?1, 'Everyday', 'checking', 'EUR', 1,
                     '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')",
            [ACCOUNT_ID],
        )
        .expect("the existing row must be writable");
        conn.execute(
            "UPDATE sync_state
             SET bootstrapped_at = '2026-12-12T00:00:00.000Z'
             WHERE id = 1",
            [],
        )
        .expect("the bootstrap marker must be writable");
    }

    let store = LocalStore::open(dir.db()).expect("the upgrade must run");
    assert_eq!(
        store.schema_version().expect("schema version"),
        i64::from(crate::SCHEMA_VERSION)
    );
    let profile = store
        .profile()
        .expect("profile read")
        .expect("a server install upgraded in place keeps the server mode");
    assert_eq!(profile.mode, ProfileMode::Server);
    assert_eq!(profile.base_currency, DEFAULT_BASE_CURRENCY);
    assert_eq!(
        store.count_active(Entity::Account).expect("accounts"),
        1,
        "the profile resolution never touches the mirror"
    );
    assert_eq!(
        store
            .profile()
            .expect("profile read")
            .expect("profile")
            .profile_id,
        profile.profile_id,
        "the backfilled profile id is stable"
    );
}
