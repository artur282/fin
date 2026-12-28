//! Behavioural tests against temporary databases.

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Once;

use rusqlite::Connection;
use serde_json::{json, Value};
use uuid::Uuid;

use super::*;

mod ai;
mod backup;
mod connect;
mod encryption;
mod http_client;
mod profile;
mod sync_engine;

const ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000001";
const OTHER_ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000002";
const CATEGORY_ID: &str = "0194f0a0-0000-7000-8000-000000000003";
const TRANSACTION_ID: &str = "0194f0a0-0000-7000-8000-000000000004";
const CHILD_CATEGORY_ID: &str = "0194f0a0-0000-7000-8000-000000000005";
const FX_RATE_ID: &str = "0194f0a0-0000-7000-8000-000000000021";
const OTHER_FX_RATE_ID: &str = "0194f0a0-0000-7000-8000-000000000022";
const SUBSCRIPTION_ID: &str = "0194f0a0-0000-7000-8000-000000000031";

static NEXT: AtomicU64 = AtomicU64::new(0);

/// Sets a fixed database encryption key once for the whole test process so
/// tests never touch the developer's OS keyring or random key files.
fn ensure_test_database_key() {
    static INIT: Once = Once::new();
    INIT.call_once(|| {
        std::env::set_var(
            DB_KEY_ENV,
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
        );
    });
}

/// Opens an encrypted fixture database for inspection with the test key.
fn inspect_connection(path: &Path) -> Connection {
    crate::encryption::test_open_encrypted(path)
}

/// A temporary directory that removes itself, and its WAL files, on drop.
struct TempDir {
    path: PathBuf,
}

impl TempDir {
    fn new(label: &str) -> Self {
        ensure_test_database_key();
        let path = std::env::temp_dir().join(format!(
            "fin-local-{}-{label}-{}",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir_all(&path).expect("the temporary directory must be creatable");
        Self { path }
    }

    fn db(&self) -> PathBuf {
        self.path.join("fin.db")
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

fn account_payload(name: &str) -> Value {
    json!({
        "id": ACCOUNT_ID,
        "name": name,
        "type": "checking",
        "currency": "EUR",
        "institution": null,
        "opening_balance_minor": 1_000,
        "archived_at": null,
        "version": 1,
        "created_at": "2026-12-01T00:00:00.000Z",
        "updated_at": "2026-12-01T00:00:00.000Z",
        "deleted_at": null
    })
}

fn category_payload(name: &str) -> Value {
    json!({
        "id": CATEGORY_ID,
        "parent_id": null,
        "name": name,
        "kind": "expense",
        "color": null,
        "version": 1,
        "created_at": "2026-12-01T00:00:00.000Z",
        "updated_at": "2026-12-01T00:00:00.000Z",
        "deleted_at": null
    })
}

fn category_row(id: &str, parent_id: Option<&str>, name: &str) -> Value {
    json!({
        "id": id,
        "parent_id": parent_id,
        "name": name,
        "kind": "expense",
        "color": null,
        "version": 1,
        "created_at": "2026-12-01T00:00:00.000Z",
        "updated_at": "2026-12-01T00:00:00.000Z",
        "deleted_at": null
    })
}

fn transaction_payload(account_id: &str) -> Value {
    json!({
        "id": TRANSACTION_ID,
        "account_id": account_id,
        "date": "2026-12-01",
        "amount_minor": -1_250,
        "currency": "EUR",
        "counterparty": "Cafe",
        "description": null,
        "category_id": null,
        "notes": null,
        "source": "desktop",
        "external_id": null,
        "version": 1,
        "created_at": "2026-12-01T00:00:00.000Z",
        "updated_at": "2026-12-01T00:00:00.000Z",
        "deleted_at": null
    })
}

fn fx_rate_entity() -> Entity {
    "fx_rate"
        .parse()
        .expect("fx_rate must be a registered mirror entity")
}

fn fx_rate_payload_for(id: &str, version: i64, rate_micros: i64) -> Value {
    json!({
        "id": id,
        "from_currency": "EUR",
        "to_currency": "USD",
        "rate_date": "2026-12-01",
        "rate_micros": rate_micros,
        "version": version,
        "created_at": "2026-12-01T00:00:00.000Z",
        "updated_at": "2026-12-01T00:00:00.000Z",
        "deleted_at": null
    })
}

fn fx_rate_payload(version: i64, rate_micros: i64) -> Value {
    fx_rate_payload_for(FX_RATE_ID, version, rate_micros)
}

fn account_create(seq: i64, entity_id: &str, name: &str) -> RemoteChange {
    RemoteChange {
        seq,
        entity: Entity::Account,
        entity_id: entity_id.to_string(),
        op: MutationOp::Create,
        version: 1,
        payload: account_payload(name),
    }
}

fn account_change(seq: i64, op: MutationOp, version: i64, name: &str) -> RemoteChange {
    RemoteChange {
        seq,
        entity: Entity::Account,
        entity_id: ACCOUNT_ID.to_string(),
        op,
        version,
        payload: account_payload(name),
    }
}

#[test]
fn opening_a_database_creates_the_versioned_mirror_schema() {
    let dir = TempDir::new("schema");
    let store = LocalStore::open(dir.db()).expect("the temporary database must open");
    assert_eq!(
        store.schema_version().expect("schema version"),
        i64::from(SCHEMA_VERSION)
    );

    let conn = inspect_connection(&dir.db());
    let tables: Vec<String> = conn
        .prepare("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
        .expect("the table query must prepare")
        .query_map([], |row| row.get(0))
        .expect("the table query must run")
        .collect::<rusqlite::Result<Vec<String>>>()
        .expect("the table names must be readable");
    assert_eq!(
        tables,
        vec![
            "accounts",
            "budgets",
            "categories",
            "conflicts",
            "fx_rates",
            "goals",
            "outbox_mutations",
            "profile",
            "schema_migrations",
            "subscriptions",
            "sync_state",
            "transactions",
        ]
    );

    let indexes: Vec<String> = conn
        .prepare("SELECT name FROM sqlite_master WHERE type = 'index' ORDER BY name")
        .expect("the index query must prepare")
        .query_map([], |row| row.get(0))
        .expect("the index query must run")
        .collect::<rusqlite::Result<Vec<String>>>()
        .expect("the index names must be readable");
    for expected in [
        "ix_accounts_deleted_at",
        "ix_categories_parent_id",
        "ix_fx_rates_deleted_at",
        "ix_outbox_mutations_created",
        "ix_transactions_account_id",
        "ix_transactions_deleted_at",
        "ux_fx_rates_pair_date",
        "ux_transactions_external_id",
    ] {
        assert!(
            indexes.iter().any(|index| index == expected),
            "missing index {expected} in {indexes:?}"
        );
    }

    let mode: String = conn
        .query_row("PRAGMA journal_mode", [], |row| row.get(0))
        .expect("the journal mode must be readable");
    assert_eq!(mode, "wal");

    let states: i64 = conn
        .query_row("SELECT COUNT(*) FROM sync_state", [], |row| row.get(0))
        .expect("the cursor row must exist");
    assert_eq!(states, 1);
}

#[test]
fn reopening_does_not_reapply_migrations_or_reset_the_cursor() {
    let dir = TempDir::new("reopen");
    {
        let store = LocalStore::open(dir.db()).expect("the first open must migrate");
        assert_eq!(store.last_seq().expect("cursor"), 0);
    }
    let store = LocalStore::open(dir.db()).expect("the second open must reuse the schema");
    assert_eq!(store.pending_count().expect("pending count"), 0);

    let conn = inspect_connection(&dir.db());
    let migrations: i64 = conn
        .query_row("SELECT COUNT(*) FROM schema_migrations", [], |row| {
            row.get(0)
        })
        .expect("migration rows");
    assert_eq!(migrations, i64::from(SCHEMA_VERSION));
    let states: i64 = conn
        .query_row("SELECT COUNT(*) FROM sync_state", [], |row| row.get(0))
        .expect("cursor rows");
    assert_eq!(states, 1);
}

#[test]
fn a_newer_schema_version_is_rejected() {
    let dir = TempDir::new("future");
    drop(LocalStore::open(dir.db()).expect("the fixture database must open"));

    let conn = inspect_connection(&dir.db());
    conn.execute(
        "INSERT INTO schema_migrations (version, applied_at) VALUES (99, '2026-12-12T00:00:00.000Z')",
        [],
    )
    .expect("the future migration row must be writable");
    drop(conn);

    let error = LocalStore::open(dir.db()).expect_err("a newer schema must be rejected");
    assert!(
        matches!(
            error,
            StoreError::SchemaTooNew {
                found: 99,
                supported: SCHEMA_VERSION
            }
        ),
        "unexpected error: {error}"
    );
}

#[test]
fn enqueue_records_one_pending_create_with_a_v7_mutation_id() {
    let dir = TempDir::new("enqueue");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let payload = account_payload("Everyday");
    let outcome = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Create,
            base_version: 0,
            payload: payload.clone(),
        })
        .expect("a create must queue");

    let EnqueueOutcome::Queued {
        mutation_id,
        coalesced,
    } = outcome
    else {
        panic!("a create must queue, got {outcome:?}");
    };
    assert!(!coalesced);
    assert_eq!(
        Uuid::parse_str(&mutation_id)
            .expect("the mutation id must be a UUID")
            .get_version_num(),
        7
    );
    assert_eq!(store.pending_count().expect("count"), 1);

    let pending = store.pending_mutations(10).expect("list");
    assert_eq!(pending.len(), 1);
    assert_eq!(pending[0].mutation_id, mutation_id);
    assert_eq!(pending[0].entity, Entity::Account);
    assert_eq!(pending[0].entity_id, ACCOUNT_ID);
    assert_eq!(pending[0].op, MutationOp::Create);
    assert_eq!(pending[0].base_version, 0);
    assert_eq!(pending[0].payload, payload);
    assert!(!pending[0].created_at.is_empty());
    assert!(!pending[0].updated_at.is_empty());
}

#[test]
fn a_later_edit_coalesces_into_the_pending_create() {
    let dir = TempDir::new("coalesce-create");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let created = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Create,
            base_version: 0,
            payload: account_payload("Everyday"),
        })
        .expect("create");
    let EnqueueOutcome::Queued {
        mutation_id: create_id,
        ..
    } = created
    else {
        panic!("a create must queue");
    };

    let outcome = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 1,
            payload: json!({ "name": "Main" }),
        })
        .expect("update");
    let EnqueueOutcome::Queued {
        mutation_id,
        coalesced,
    } = outcome
    else {
        panic!("an edit over a pending create must coalesce");
    };
    assert!(coalesced);
    assert_eq!(mutation_id, create_id);
    assert_eq!(store.pending_count().expect("count"), 1);

    let pending = store
        .pending_for_entity(Entity::Account, ACCOUNT_ID)
        .expect("lookup")
        .expect("the coalesced mutation must exist");
    assert_eq!(pending.op, MutationOp::Create);
    assert_eq!(pending.base_version, 0);
    assert_eq!(pending.payload["name"], json!("Main"));
    assert_eq!(pending.payload["currency"], json!("EUR"));
}

#[test]
fn repeated_updates_keep_the_first_mutation_and_base_version() {
    let dir = TempDir::new("coalesce-update");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let first = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 3,
            payload: json!({ "name": "A" }),
        })
        .expect("first update");
    let EnqueueOutcome::Queued {
        mutation_id: first_id,
        ..
    } = first
    else {
        panic!("an update must queue");
    };

    let second = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 9,
            payload: json!({ "institution": "Bank" }),
        })
        .expect("second update");
    let EnqueueOutcome::Queued {
        mutation_id,
        coalesced,
    } = second
    else {
        panic!("a second update must coalesce");
    };
    assert!(coalesced);
    assert_eq!(mutation_id, first_id);

    let pending = store
        .pending_for_entity(Entity::Account, ACCOUNT_ID)
        .expect("lookup")
        .expect("the coalesced mutation must exist");
    assert_eq!(pending.op, MutationOp::Update);
    assert_eq!(pending.base_version, 3);
    assert_eq!(pending.payload["name"], json!("A"));
    assert_eq!(pending.payload["institution"], json!("Bank"));
}

#[test]
fn a_delete_replaces_a_pending_update() {
    let dir = TempDir::new("delete-update");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let updated = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 2,
            payload: json!({ "name": "A" }),
        })
        .expect("update");
    let EnqueueOutcome::Queued {
        mutation_id: update_id,
        ..
    } = updated
    else {
        panic!("an update must queue");
    };

    let outcome = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Delete,
            base_version: 2,
            payload: json!({ "name": "ignored" }),
        })
        .expect("delete");
    let EnqueueOutcome::Queued {
        mutation_id,
        coalesced,
    } = outcome
    else {
        panic!("a delete must replace the pending update");
    };
    assert!(coalesced);
    assert_eq!(mutation_id, update_id);
    assert_eq!(store.pending_count().expect("count"), 1);

    let pending = store
        .pending_for_entity(Entity::Account, ACCOUNT_ID)
        .expect("lookup")
        .expect("the delete must exist");
    assert_eq!(pending.op, MutationOp::Delete);
    assert_eq!(pending.base_version, 2);
    assert_eq!(pending.payload, json!({}));
}

#[test]
fn deleting_an_unsynced_create_cancels_it() {
    let dir = TempDir::new("delete-create");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let created = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Create,
            base_version: 0,
            payload: account_payload("Draft"),
        })
        .expect("create");
    let EnqueueOutcome::Queued {
        mutation_id: create_id,
        ..
    } = created
    else {
        panic!("a create must queue");
    };

    let outcome = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Delete,
            base_version: 1,
            payload: json!({}),
        })
        .expect("delete");
    assert_eq!(
        outcome,
        EnqueueOutcome::Cancelled {
            mutation_id: create_id
        }
    );
    assert_eq!(store.pending_count().expect("count"), 0);
    assert!(store
        .pending_for_entity(Entity::Account, ACCOUNT_ID)
        .expect("lookup")
        .is_none());
    assert!(store.pending_mutations(10).expect("list").is_empty());
}

#[test]
fn the_pending_list_keeps_creation_order_and_honours_the_limit() {
    let dir = TempDir::new("pending-list");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let mut ids = Vec::new();
    for (entity, entity_id, payload) in [
        (Entity::Account, ACCOUNT_ID, account_payload("A")),
        (Entity::Category, CATEGORY_ID, category_payload("Food")),
        (
            Entity::Goal,
            OTHER_ACCOUNT_ID,
            json!({
                "name": "Trip",
                "target_minor": 200_000,
                "currency": "EUR",
                "target_date": "2027-06-01",
                "account_id": null,
                "version": 1,
                "created_at": "2026-12-01T00:00:00.000Z",
                "updated_at": "2026-12-01T00:00:00.000Z",
                "deleted_at": null
            }),
        ),
    ] {
        let outcome = store
            .enqueue(NewMutation {
                entity,
                entity_id: entity_id.to_string(),
                op: MutationOp::Create,
                base_version: 0,
                payload,
            })
            .expect("create");
        let EnqueueOutcome::Queued { mutation_id, .. } = outcome else {
            panic!("a create must queue");
        };
        ids.push(mutation_id);
    }

    assert_eq!(store.pending_count().expect("count"), 3);
    let limited: Vec<String> = store
        .pending_mutations(2)
        .expect("limited list")
        .into_iter()
        .map(|pending| pending.mutation_id)
        .collect();
    assert_eq!(limited, ids[..2]);
    let all: Vec<String> = store
        .pending_mutations(100)
        .expect("full list")
        .into_iter()
        .map(|pending| pending.mutation_id)
        .collect();
    assert_eq!(all, ids);
}

#[test]
fn list_active_returns_rows_ordered_by_creation_time_and_id() {
    let dir = TempDir::new("list-active");
    let mut store = LocalStore::open(dir.db()).expect("open");

    const EARLY_ID: &str = "0194f0a0-0000-7000-8000-000000000009";
    let mut late = account_payload("Late");
    late["created_at"] = json!("2026-12-02T00:00:00.000Z");
    let mut early_b = account_payload("Early B");
    early_b["id"] = json!(OTHER_ACCOUNT_ID);
    early_b["created_at"] = json!("2026-12-01T00:00:00.000Z");
    let mut early_a = account_payload("Early A");
    early_a["id"] = json!(EARLY_ID);
    early_a["created_at"] = json!("2026-12-01T00:00:00.000Z");
    let mut removed = account_payload("Removed");
    removed["id"] = json!("0194f0a0-0000-7000-8000-000000000010");
    removed["deleted_at"] = json!("2026-12-12T00:00:00.000Z");

    let create = |seq: i64, payload: Value| RemoteChange {
        seq,
        entity: Entity::Account,
        entity_id: payload["id"]
            .as_str()
            .expect("the fixture has an id")
            .to_string(),
        op: MutationOp::Create,
        version: 1,
        payload,
    };
    let delete = |seq: i64, payload: Value| RemoteChange {
        seq,
        entity: Entity::Account,
        entity_id: payload["id"]
            .as_str()
            .expect("the fixture has an id")
            .to_string(),
        op: MutationOp::Delete,
        version: 2,
        payload,
    };
    store
        .apply_batch(
            &[
                create(1, late),
                create(2, early_b),
                create(3, early_a),
                delete(4, removed),
            ],
            4,
        )
        .expect("seed");

    let rows = store.list_active(Entity::Account).expect("list");
    let ids: Vec<&str> = rows
        .iter()
        .map(|row| row["id"].as_str().expect("every row has an id"))
        .collect();
    assert_eq!(
        ids,
        vec![OTHER_ACCOUNT_ID, EARLY_ID, ACCOUNT_ID],
        "rows must be ordered by created_at, then id"
    );
    assert_eq!(rows[2]["name"], json!("Late"));
    assert_eq!(rows[2]["opening_balance_minor"], json!(1_000));
    assert_eq!(rows[2]["version"], json!(1));
    assert!(
        rows.iter().all(|row| row["deleted_at"].is_null()),
        "tombstones must stay out of the list: {rows:?}"
    );

    let bounded = store
        .list_active_limited(Entity::Account, 2)
        .expect("limited list");
    let limited: Vec<&str> = bounded
        .iter()
        .map(|row| row["id"].as_str().expect("every row has an id"))
        .collect();
    assert_eq!(limited, vec![OTHER_ACCOUNT_ID, EARLY_ID]);

    assert!(store
        .list_active(Entity::Category)
        .expect("empty list")
        .is_empty());
}

#[test]
fn invalid_mutations_are_rejected_and_leave_the_outbox_unchanged() {
    let dir = TempDir::new("invalid");
    let mut store = LocalStore::open(dir.db()).expect("open");

    let bad_id = store.enqueue(NewMutation {
        entity: Entity::Account,
        entity_id: "not-a-uuid".to_string(),
        op: MutationOp::Create,
        base_version: 0,
        payload: account_payload("A"),
    });
    assert!(
        matches!(bad_id, Err(StoreError::InvalidMutation(_))),
        "unexpected result: {bad_id:?}"
    );

    let bad_base = store.enqueue(NewMutation {
        entity: Entity::Account,
        entity_id: ACCOUNT_ID.to_string(),
        op: MutationOp::Create,
        base_version: 2,
        payload: account_payload("A"),
    });
    assert!(
        matches!(bad_base, Err(StoreError::InvalidMutation(_))),
        "unexpected result: {bad_base:?}"
    );
    assert_eq!(store.pending_count().expect("count"), 0);

    store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 2,
            payload: json!({ "name": "A" }),
        })
        .expect("update");
    store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Delete,
            base_version: 2,
            payload: json!({}),
        })
        .expect("delete");

    let edit_after_delete = store.enqueue(NewMutation {
        entity: Entity::Account,
        entity_id: ACCOUNT_ID.to_string(),
        op: MutationOp::Update,
        base_version: 3,
        payload: json!({ "name": "B" }),
    });
    assert!(
        matches!(edit_after_delete, Err(StoreError::InvalidMutation(_))),
        "unexpected result: {edit_after_delete:?}"
    );
    assert_eq!(store.pending_count().expect("count"), 1);
    assert_eq!(
        store
            .pending_for_entity(Entity::Account, ACCOUNT_ID)
            .expect("lookup")
            .expect("the delete must survive")
            .op,
        MutationOp::Delete
    );
}

#[test]
fn applying_a_create_inserts_the_row_and_advances_the_cursor() {
    let dir = TempDir::new("apply-create");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let outcome = store
        .apply_batch(&[account_create(4, ACCOUNT_ID, "Everyday")], 4)
        .expect("apply");

    assert_eq!(
        outcome,
        BatchOutcome {
            applied: 1,
            skipped: 0,
            last_seq: 4
        }
    );
    assert_eq!(store.last_seq().expect("cursor"), 4);
    assert_eq!(store.count_active(Entity::Account).expect("active"), 1);
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["name"], json!("Everyday"));
    assert_eq!(row["type"], json!("checking"));
    assert_eq!(row["opening_balance_minor"], json!(1_000));
    assert_eq!(row["version"], json!(1));
    assert_eq!(row["deleted_at"], Value::Null);
}

#[test]
fn pull_updates_apply_at_the_same_or_a_newer_version_and_skip_older_ones() {
    let dir = TempDir::new("apply-version");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Everyday")], 1)
        .expect("create");

    let updated = store
        .apply_batch(&[account_change(2, MutationOp::Update, 2, "Updated")], 2)
        .expect("update");
    assert_eq!(
        updated,
        BatchOutcome {
            applied: 1,
            skipped: 0,
            last_seq: 2
        }
    );

    // The pull is server-authoritative: the change a push produced carries the
    // same version the push already stored, and its payload must still land.
    let same_version = store
        .apply_batch(
            &[account_change(
                3,
                MutationOp::Update,
                2,
                "ServerAuthoritative",
            )],
            3,
        )
        .expect("same version");
    assert_eq!(
        same_version,
        BatchOutcome {
            applied: 1,
            skipped: 0,
            last_seq: 3
        }
    );

    let stale = store
        .apply_batch(&[account_change(4, MutationOp::Update, 1, "Stale")], 4)
        .expect("stale");
    assert_eq!(
        stale,
        BatchOutcome {
            applied: 0,
            skipped: 1,
            last_seq: 4
        }
    );

    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["name"], json!("ServerAuthoritative"));
    assert_eq!(row["version"], json!(2));
}

#[test]
fn applying_a_delete_keeps_a_tombstone_and_hides_the_row() {
    let dir = TempDir::new("apply-delete");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Everyday")], 1)
        .expect("create");

    let mut payload = account_payload("Everyday");
    payload["deleted_at"] = json!("2026-12-12T08:00:00.000Z");
    let deleted = store
        .apply_batch(
            &[RemoteChange {
                seq: 2,
                entity: Entity::Account,
                entity_id: ACCOUNT_ID.to_string(),
                op: MutationOp::Delete,
                version: 2,
                payload,
            }],
            2,
        )
        .expect("delete");

    assert_eq!(deleted.applied, 1);
    assert_eq!(store.count_active(Entity::Account).expect("active"), 0);
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the tombstone must stay on disk");
    assert_eq!(row["deleted_at"], json!("2026-12-12T08:00:00.000Z"));
    assert_eq!(row["version"], json!(2));
}

#[test]
fn applying_a_delete_for_an_absent_row_inserts_the_tombstone() {
    let dir = TempDir::new("apply-absent-delete");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let mut payload = account_payload("Removed");
    payload["deleted_at"] = json!("2026-12-12T09:00:00.000Z");
    let outcome = store
        .apply_batch(
            &[RemoteChange {
                seq: 1,
                entity: Entity::Account,
                entity_id: OTHER_ACCOUNT_ID.to_string(),
                op: MutationOp::Delete,
                version: 3,
                payload,
            }],
            1,
        )
        .expect("delete");

    assert_eq!(outcome.applied, 1);
    assert_eq!(store.count_active(Entity::Account).expect("active"), 0);
    let row = store
        .entity_json(Entity::Account, OTHER_ACCOUNT_ID)
        .expect("read")
        .expect("the tombstone must exist");
    assert_eq!(row["deleted_at"], json!("2026-12-12T09:00:00.000Z"));
    assert_eq!(row["version"], json!(3));
}

#[test]
fn replaying_a_batch_leaves_the_same_rows_and_cursor() {
    let dir = TempDir::new("replay");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let changes = vec![
        account_create(1, ACCOUNT_ID, "Everyday"),
        RemoteChange {
            seq: 2,
            entity: Entity::Category,
            entity_id: CATEGORY_ID.to_string(),
            op: MutationOp::Create,
            version: 1,
            payload: category_payload("Food"),
        },
    ];

    let first = store.apply_batch(&changes, 2).expect("first apply");
    assert_eq!(
        first,
        BatchOutcome {
            applied: 2,
            skipped: 0,
            last_seq: 2
        }
    );
    let account_before = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read");
    let category_before = store
        .entity_json(Entity::Category, CATEGORY_ID)
        .expect("read");

    // A replay re-applies the same server rows: the writes are idempotent, so
    // the stored JSON and the cursor stay identical.
    let second = store.apply_batch(&changes, 2).expect("replay");
    assert_eq!(second.last_seq, 2);
    assert_eq!(
        store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read"),
        account_before
    );
    assert_eq!(
        store
            .entity_json(Entity::Category, CATEGORY_ID)
            .expect("read"),
        category_before
    );
    assert_eq!(store.last_seq().expect("cursor"), 2);
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
    assert_eq!(store.count_active(Entity::Category).expect("categories"), 1);
}

#[test]
fn a_failing_change_rolls_back_the_batch_and_the_cursor() {
    let dir = TempDir::new("rollback");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let good = account_create(1, ACCOUNT_ID, "Everyday");
    let broken = RemoteChange {
        seq: 2,
        entity: Entity::Account,
        entity_id: OTHER_ACCOUNT_ID.to_string(),
        op: MutationOp::Create,
        version: 1,
        payload: json!({ "name": "Broken" }),
    };

    let error = store
        .apply_batch(&[good, broken], 2)
        .expect_err("a malformed change must fail the batch");
    assert!(
        matches!(error, StoreError::InvalidPayload(_)),
        "unexpected error: {error}"
    );
    assert_eq!(store.last_seq().expect("cursor"), 0);
    assert_eq!(store.count_active(Entity::Account).expect("active"), 0);
    assert!(store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .is_none());
}

#[test]
fn the_cursor_only_moves_forward() {
    let dir = TempDir::new("cursor");
    let mut store = LocalStore::open(dir.db()).expect("open");

    let first = store.apply_batch(&[], 10).expect("first batch");
    assert_eq!(
        first,
        BatchOutcome {
            applied: 0,
            skipped: 0,
            last_seq: 10
        }
    );
    let stale = store.apply_batch(&[], 4).expect("stale batch");
    assert_eq!(stale.last_seq, 10);
    assert_eq!(store.last_seq().expect("cursor"), 10);
}

#[test]
fn a_child_change_without_its_parent_is_rejected_atomically() {
    let dir = TempDir::new("foreign-key");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let change = RemoteChange {
        seq: 1,
        entity: Entity::Transaction,
        entity_id: TRANSACTION_ID.to_string(),
        op: MutationOp::Create,
        version: 1,
        payload: transaction_payload(ACCOUNT_ID),
    };

    let error = store
        .apply_batch(&[change], 1)
        .expect_err("a transaction without its account must be rejected");
    assert!(
        matches!(error, StoreError::Sqlite(_)),
        "unexpected error: {error}"
    );
    assert_eq!(store.last_seq().expect("cursor"), 0);
    assert_eq!(store.count_active(Entity::Transaction).expect("active"), 0);
}

#[test]
fn migration_two_adds_the_conflict_store_and_the_bootstrap_marker() {
    let dir = TempDir::new("schema-2");
    let store = LocalStore::open(dir.db()).expect("open");
    assert_eq!(
        store.schema_version().expect("schema version"),
        i64::from(SCHEMA_VERSION)
    );
    assert!(!store.bootstrap_done().expect("bootstrap marker"));
    assert_eq!(store.conflict_count().expect("conflict count"), 0);

    let conn = inspect_connection(&dir.db());
    let columns: Vec<String> = conn
        .prepare("SELECT name FROM pragma_table_info('sync_state') ORDER BY cid")
        .expect("the column query must prepare")
        .query_map([], |row| row.get(0))
        .expect("the column query must run")
        .collect::<rusqlite::Result<Vec<String>>>()
        .expect("the column names must be readable");
    assert!(
        columns.iter().any(|column| column == "bootstrapped_at"),
        "missing bootstrapped_at in {columns:?}"
    );

    let indexes: Vec<String> = conn
        .prepare("SELECT name FROM sqlite_master WHERE type = 'index' ORDER BY name")
        .expect("the index query must prepare")
        .query_map([], |row| row.get(0))
        .expect("the index query must run")
        .collect::<rusqlite::Result<Vec<String>>>()
        .expect("the index names must be readable");
    assert!(
        indexes.iter().any(|index| index == "ix_conflicts_pending"),
        "missing the pending conflict index in {indexes:?}"
    );
}

#[test]
fn push_result_removes_applied_mutations_and_advances_the_mirror_version() {
    let dir = TempDir::new("push-applied");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Everyday")], 1)
        .expect("seed");

    let queued = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 1,
            payload: json!({ "name": "Renamed" }),
        })
        .expect("queue");
    let EnqueueOutcome::Queued { mutation_id, .. } = queued else {
        panic!("an update must queue");
    };

    let outcome = store
        .apply_push_result(
            &[AppliedPush {
                mutation_id: mutation_id.clone(),
                entity_id: ACCOUNT_ID.to_string(),
                version: 2,
            }],
            &[],
        )
        .expect("apply");

    assert_eq!(
        outcome,
        PushOutcome {
            applied: 1,
            conflicts: 0
        }
    );
    assert_eq!(store.pending_count().expect("pending count"), 0);
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["version"], json!(2));
    // The payload itself arrives with the next pull, not from the push response.
    assert_eq!(row["name"], json!("Everyday"));
}

#[test]
fn a_push_result_never_rewinds_a_newer_mirror_version() {
    let dir = TempDir::new("push-rewind");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Everyday")], 1)
        .expect("seed");

    let first = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 1,
            payload: json!({ "name": "A" }),
        })
        .expect("queue");
    let EnqueueOutcome::Queued {
        mutation_id: first_id,
        ..
    } = first
    else {
        panic!("an update must queue");
    };
    store
        .apply_push_result(
            &[AppliedPush {
                mutation_id: first_id,
                entity_id: ACCOUNT_ID.to_string(),
                version: 5,
            }],
            &[],
        )
        .expect("the first response must apply");

    let second = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 5,
            payload: json!({ "name": "B" }),
        })
        .expect("queue");
    let EnqueueOutcome::Queued {
        mutation_id: second_id,
        ..
    } = second
    else {
        panic!("an update must queue");
    };
    let stale = store
        .apply_push_result(
            &[AppliedPush {
                mutation_id: second_id,
                entity_id: ACCOUNT_ID.to_string(),
                version: 2,
            }],
            &[],
        )
        .expect("a stale response must still clear the outbox");

    assert_eq!(stale.applied, 1);
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["version"], json!(5));
}

#[test]
fn a_coalesced_create_keeps_the_server_version() {
    let dir = TempDir::new("push-create-rewind");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let entity_id = Uuid::now_v7().to_string();
    let created = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: entity_id.clone(),
            payload: json!({
                "name": "Offline",
                "type": "checking",
                "currency": "EUR",
                "opening_balance_minor": 0
            }),
        })
        .expect("create");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Update,
            entity_id: entity_id.clone(),
            payload: json!({ "name": "Renamed offline" }),
        })
        .expect("update");
    let row = store
        .entity_json(Entity::Account, &entity_id)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(
        row["version"],
        json!(1),
        "a coalesced create must not speculate past the version the server assigns"
    );

    // The applied response confirms version 1; the mirror must stay there so
    // the next update queues base_version 1.
    store
        .apply_push_result(
            &[AppliedPush {
                mutation_id: created.mutation_id,
                entity_id: entity_id.clone(),
                version: 1,
            }],
            &[],
        )
        .expect("the applied create must land");
    let row = store
        .entity_json(Entity::Account, &entity_id)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["version"], json!(1));

    let next = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Update,
            entity_id: entity_id.clone(),
            payload: json!({ "name": "Later" }),
        })
        .expect("an update after the applied create must queue");
    assert_eq!(next.version, 2);
    let pending = store
        .pending_for_entity(Entity::Account, &entity_id)
        .expect("pending")
        .expect("the update must queue");
    assert_eq!(pending.op, MutationOp::Update);
    assert_eq!(pending.base_version, 1);
}

#[test]
fn a_budget_update_normalizes_the_stored_rollover_boolean() {
    let dir = TempDir::new("write-budget-rollover");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let budget_id = Uuid::now_v7().to_string();
    store
        .apply_batch(
            &[RemoteChange {
                seq: 1,
                entity: Entity::Budget,
                entity_id: budget_id.clone(),
                op: MutationOp::Create,
                version: 1,
                payload: json!({
                    "period": "month",
                    "amount_minor": 5_000,
                    "currency": "EUR",
                    "rollover": false,
                    "category_id": null
                }),
            }],
            1,
        )
        .expect("seed the budget");

    let write = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Budget,
            op: MutationOp::Update,
            entity_id: budget_id.clone(),
            payload: json!({ "rollover": true }),
        })
        .expect("a rollover edit must write");
    assert_eq!(write.version, 2);

    let row = store
        .entity_json(Entity::Budget, &budget_id)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["rollover"], json!(1), "the mirror stores 0/1");
    let pending = store
        .pending_for_entity(Entity::Budget, &budget_id)
        .expect("pending")
        .expect("the edit must queue");
    assert_eq!(
        pending.payload["rollover"],
        json!(true),
        "the API payload keeps the JSON boolean"
    );
}

#[test]
fn an_update_patch_cannot_override_the_managed_keys() {
    let dir = TempDir::new("write-managed-keys");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Everyday")], 1)
        .expect("seed");

    let write = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Update,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({
                "name": "Renamed",
                "id": OTHER_ACCOUNT_ID,
                "version": 99,
                "created_at": "1999-01-01T00:00:00.000Z"
            }),
        })
        .expect("the write must succeed");
    assert_eq!(write.version, 2);

    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["name"], json!("Renamed"));
    assert_eq!(row["id"], json!(ACCOUNT_ID));
    assert_eq!(row["version"], json!(2), "the store owns the version");
    assert_ne!(row["created_at"], json!("1999-01-01T00:00:00.000Z"));
}

#[test]
fn a_pull_at_the_optimistic_version_overwrites_the_local_edit() {
    let dir = TempDir::new("write-pull-equal");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Everyday")], 1)
        .expect("seed");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Update,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({ "name": "Mine" }),
        })
        .expect("the local edit must write");

    let outcome = store
        .apply_batch(&[account_change(2, MutationOp::Update, 2, "Theirs")], 2)
        .expect("the pull must apply");
    assert_eq!(outcome.applied, 1);
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(
        row["name"],
        json!("Theirs"),
        "the server payload wins at the same version"
    );
}

#[test]
fn a_push_conflict_moves_from_the_outbox_into_the_conflict_store() {
    let dir = TempDir::new("push-conflict");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Everyday")], 1)
        .expect("seed");

    let queued = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 1,
            payload: json!({ "name": "Mine" }),
        })
        .expect("queue");
    let EnqueueOutcome::Queued { mutation_id, .. } = queued else {
        panic!("an update must queue");
    };

    let outcome = store
        .apply_push_result(
            &[],
            &[PushConflict {
                mutation_id: mutation_id.clone(),
                server_version: Some(3),
                server_payload: Some(json!({ "name": "Theirs" })),
                reason: "version_conflict".to_string(),
            }],
        )
        .expect("apply");

    assert_eq!(
        outcome,
        PushOutcome {
            applied: 0,
            conflicts: 1
        }
    );
    assert_eq!(store.pending_count().expect("pending count"), 0);
    assert_eq!(store.conflict_count().expect("conflict count"), 1);

    let conflicts = store.conflicts(10).expect("list");
    assert_eq!(conflicts.len(), 1);
    let conflict = &conflicts[0];
    assert_eq!(conflict.mutation_id, mutation_id);
    assert_eq!(conflict.entity, Entity::Account);
    assert_eq!(conflict.entity_id, ACCOUNT_ID);
    assert_eq!(conflict.op, MutationOp::Update);
    assert_eq!(conflict.base_version, 1);
    assert_eq!(conflict.server_version, Some(3));
    assert_eq!(conflict.server_payload, Some(json!({ "name": "Theirs" })));
    assert_eq!(conflict.reason, "version_conflict");
    assert!(!conflict.created_at.is_empty());
    assert!(conflict.resolved_at.is_none());

    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["version"], json!(1));
}

#[test]
fn a_push_result_for_an_unknown_mutation_leaves_the_outbox_and_the_mirror_untouched() {
    let dir = TempDir::new("push-unknown");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Everyday")], 1)
        .expect("seed");
    store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 1,
            payload: json!({ "name": "Mine" }),
        })
        .expect("queue");

    let error = store
        .apply_push_result(
            &[AppliedPush {
                mutation_id: Uuid::now_v7().to_string(),
                entity_id: ACCOUNT_ID.to_string(),
                version: 2,
            }],
            &[],
        )
        .expect_err("an unknown mutation must fail the response");
    assert!(
        matches!(error, StoreError::UnknownMutation(_)),
        "unexpected error: {error}"
    );

    assert_eq!(store.pending_count().expect("pending count"), 1);
    assert_eq!(store.conflict_count().expect("conflict count"), 0);
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["version"], json!(1));
}

#[test]
fn a_push_result_for_another_entity_id_is_rejected() {
    let dir = TempDir::new("push-entity");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Everyday")], 1)
        .expect("seed");
    let queued = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 1,
            payload: json!({ "name": "Mine" }),
        })
        .expect("queue");
    let EnqueueOutcome::Queued { mutation_id, .. } = queued else {
        panic!("an update must queue");
    };

    let error = store
        .apply_push_result(
            &[AppliedPush {
                mutation_id,
                entity_id: OTHER_ACCOUNT_ID.to_string(),
                version: 2,
            }],
            &[],
        )
        .expect_err("a mismatched entity id must fail the response");
    assert!(
        matches!(error, StoreError::InvalidMutation(_)),
        "unexpected error: {error}"
    );
    assert_eq!(store.pending_count().expect("pending count"), 1);
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["version"], json!(1));
}

#[test]
fn conflicts_list_pending_rows_in_creation_order_and_resolve_hides_them() {
    let dir = TempDir::new("conflicts");
    let mut store = LocalStore::open(dir.db()).expect("open");

    let mut ids = Vec::new();
    for (entity, entity_id, payload, reason) in [
        (
            Entity::Account,
            ACCOUNT_ID,
            account_payload("A"),
            "version_conflict",
        ),
        (
            Entity::Category,
            CATEGORY_ID,
            category_payload("Food"),
            "duplicate_external_id",
        ),
    ] {
        let queued = store
            .enqueue(NewMutation {
                entity,
                entity_id: entity_id.to_string(),
                op: MutationOp::Create,
                base_version: 0,
                payload,
            })
            .expect("queue");
        let EnqueueOutcome::Queued { mutation_id, .. } = queued else {
            panic!("a create must queue");
        };
        store
            .apply_push_result(
                &[],
                &[PushConflict {
                    mutation_id: mutation_id.clone(),
                    server_version: None,
                    server_payload: None,
                    reason: reason.to_string(),
                }],
            )
            .expect("record the conflict");
        ids.push(mutation_id);
    }
    assert_eq!(store.conflict_count().expect("conflict count"), 2);

    // Stamp the rows out of creation order so the list order proves the
    // created_at sort instead of insertion order.
    {
        let conn = inspect_connection(&dir.db());
        conn.execute(
            "UPDATE conflicts SET created_at = '2026-12-12T09:00:00.000Z' WHERE mutation_id = ?1",
            [&ids[0]],
        )
        .expect("stamp the first conflict");
        conn.execute(
            "UPDATE conflicts SET created_at = '2026-12-12T08:00:00.000Z' WHERE mutation_id = ?1",
            [&ids[1]],
        )
        .expect("stamp the second conflict");
    }

    let listed: Vec<String> = store
        .conflicts(10)
        .expect("list")
        .into_iter()
        .map(|conflict| conflict.mutation_id)
        .collect();
    assert_eq!(listed, vec![ids[1].clone(), ids[0].clone()]);

    assert!(store.resolve_conflict(&ids[0]).expect("resolve"));
    assert_eq!(store.conflict_count().expect("conflict count"), 1);
    assert_eq!(store.conflicts(10).expect("list").len(), 1);

    let resolved: Option<String> = {
        let conn = inspect_connection(&dir.db());
        conn.query_row(
            "SELECT resolved_at FROM conflicts WHERE mutation_id = ?1",
            [&ids[0]],
            |row| row.get(0),
        )
        .expect("read the resolution")
    };
    assert!(resolved.is_some());

    assert!(!store.resolve_conflict(&ids[0]).expect("resolve again"));
    assert!(!store
        .resolve_conflict(&Uuid::now_v7().to_string())
        .expect("resolve an unknown id"));
}

#[test]
fn bootstrap_replaces_every_mirror_row_and_sets_the_cursor() {
    let dir = TempDir::new("bootstrap");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(
            &[
                account_create(1, ACCOUNT_ID, "Old"),
                RemoteChange {
                    seq: 2,
                    entity: Entity::Category,
                    entity_id: CATEGORY_ID.to_string(),
                    op: MutationOp::Create,
                    version: 1,
                    payload: category_payload("Food"),
                },
            ],
            2,
        )
        .expect("seed");

    let mut replacement = account_payload("Everyday");
    replacement["id"] = json!(OTHER_ACCOUNT_ID);
    let snapshot = BootstrapSnapshot {
        accounts: vec![replacement],
        last_seq: 7,
        ..BootstrapSnapshot::default()
    };
    store
        .replace_from_bootstrap(&snapshot)
        .expect("the bootstrap must replace the mirror");

    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
    assert_eq!(store.count_active(Entity::Category).expect("categories"), 0);
    assert!(store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .is_none());
    let row = store
        .entity_json(Entity::Account, OTHER_ACCOUNT_ID)
        .expect("read")
        .expect("the bootstrapped row must exist");
    assert_eq!(row["name"], json!("Everyday"));
    assert_eq!(store.last_seq().expect("cursor"), 7);
    assert!(store.bootstrap_done().expect("bootstrap marker"));
}

#[test]
fn bootstrap_is_rejected_while_the_outbox_has_mutations() {
    let dir = TempDir::new("bootstrap-pending");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Old")], 2)
        .expect("seed");
    store
        .enqueue(NewMutation {
            entity: Entity::Category,
            entity_id: CATEGORY_ID.to_string(),
            op: MutationOp::Create,
            base_version: 0,
            payload: category_payload("Food"),
        })
        .expect("queue");

    let mut replacement = account_payload("Everyday");
    replacement["id"] = json!(OTHER_ACCOUNT_ID);
    let snapshot = BootstrapSnapshot {
        accounts: vec![replacement],
        last_seq: 9,
        ..BootstrapSnapshot::default()
    };
    let error = store
        .replace_from_bootstrap(&snapshot)
        .expect_err("a pending mutation must block the bootstrap");
    assert!(
        matches!(error, StoreError::InvalidBootstrap { pending: 1 }),
        "unexpected error: {error}"
    );

    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
    assert!(store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .is_some());
    assert!(store
        .entity_json(Entity::Account, OTHER_ACCOUNT_ID)
        .expect("read")
        .is_none());
    assert_eq!(store.last_seq().expect("cursor"), 2);
    assert!(!store.bootstrap_done().expect("bootstrap marker"));
}

#[test]
fn bootstrap_inserts_a_child_category_after_its_parent() {
    let dir = TempDir::new("bootstrap-categories");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let child = category_row(CHILD_CATEGORY_ID, Some(CATEGORY_ID), "Restaurants");
    let parent = category_row(CATEGORY_ID, None, "Food");
    let snapshot = BootstrapSnapshot {
        categories: vec![child, parent],
        last_seq: 1,
        ..BootstrapSnapshot::default()
    };

    store
        .replace_from_bootstrap(&snapshot)
        .expect("the parent must be inserted first");

    assert_eq!(store.count_active(Entity::Category).expect("categories"), 2);
    let row = store
        .entity_json(Entity::Category, CHILD_CATEGORY_ID)
        .expect("read")
        .expect("the child must exist");
    assert_eq!(row["parent_id"], json!(CATEGORY_ID));
}

#[test]
fn a_failing_bootstrap_leaves_the_previous_mirror_and_cursor_untouched() {
    let dir = TempDir::new("bootstrap-rollback");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Old")], 3)
        .expect("seed");

    let broken = json!({ "id": OTHER_ACCOUNT_ID, "version": 1 });
    let snapshot = BootstrapSnapshot {
        accounts: vec![broken],
        last_seq: 9,
        ..BootstrapSnapshot::default()
    };
    let error = store
        .replace_from_bootstrap(&snapshot)
        .expect_err("an incomplete row must fail the bootstrap");
    assert!(
        matches!(error, StoreError::InvalidPayload(_)),
        "unexpected error: {error}"
    );

    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the previous row must survive");
    assert_eq!(row["name"], json!("Old"));
    assert_eq!(store.last_seq().expect("cursor"), 3);
    assert!(!store.bootstrap_done().expect("bootstrap marker"));
}

#[test]
fn a_version_one_database_upgrades_in_place() {
    let dir = TempDir::new("upgrade");
    {
        // Build the database exactly as version 1 of this build left it: the
        // recorded migration SQL plus its row, one account and a live cursor.
        let conn = Connection::open(dir.db()).expect("the fixture must open");
        conn.execute_batch(
            "CREATE TABLE schema_migrations (
                version INTEGER PRIMARY KEY NOT NULL,
                applied_at TEXT NOT NULL
            ) STRICT;",
        )
        .expect("the migration ledger must exist");
        conn.execute_batch(schema::MIGRATIONS[0].sql)
            .expect("the version one DDL must apply");
        conn.execute(
            "INSERT INTO schema_migrations (version, applied_at)
             VALUES (1, '2026-12-01T00:00:00.000Z')",
            [],
        )
        .expect("the version one row must be recorded");
        conn.execute(
            "INSERT INTO accounts
                (id, name, type, currency, version, created_at, updated_at)
             VALUES (?1, 'Everyday', 'checking', 'EUR', 1,
                     '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')",
            [ACCOUNT_ID],
        )
        .expect("the version one row must be writable");
        conn.execute(
            "UPDATE sync_state SET last_seq = 12, updated_at = '2026-12-01T00:00:00.000Z' WHERE id = 1",
            [],
        )
        .expect("the version one cursor must be writable");
    }

    let store = LocalStore::open(dir.db()).expect("the upgrade must run");
    assert_eq!(
        store.schema_version().expect("schema version"),
        i64::from(SCHEMA_VERSION)
    );
    assert_eq!(store.last_seq().expect("cursor"), 12);
    assert!(!store.bootstrap_done().expect("bootstrap marker"));
    assert_eq!(store.conflict_count().expect("conflict count"), 0);
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
}

#[test]
fn an_account_archive_is_queued_as_the_api_boolean() {
    let dir = TempDir::new("archive-outbox");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_batch(&[account_create(1, ACCOUNT_ID, "Everyday")], 1)
        .expect("seed");

    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Update,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({ "archived_at": "2026-12-14T00:00:00.000Z" }),
        })
        .expect("archive");
    let pending = store
        .pending_for_entity(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the archive must be queued");
    assert_eq!(
        pending.payload,
        json!({ "archived": true }),
        "the outbox must send the API's archived flag, not the mirror column"
    );

    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Update,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({ "archived_at": null }),
        })
        .expect("unarchive");
    let pending = store
        .pending_for_entity(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the unarchive must stay queued");
    assert_eq!(pending.payload, json!({ "archived": false }));
}

#[test]
fn an_archived_account_create_is_queued_as_the_api_boolean() {
    let dir = TempDir::new("archive-create-outbox");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({
                "name": "Old checking",
                "type": "checking",
                "currency": "EUR",
                "opening_balance_minor": 0,
                "archived_at": "2026-12-03T00:00:00.000Z"
            }),
        })
        .expect("create archived");
    let pending = store
        .pending_for_entity(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the create must be queued");
    assert_eq!(pending.op, MutationOp::Create);
    assert_eq!(
        pending.payload["archived"],
        json!(true),
        "the outbox must send the API's archived flag on create"
    );
    assert!(!pending
        .payload
        .as_object()
        .expect("the create payload is an object")
        .contains_key("archived_at"));
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("row")
        .expect("the account must exist");
    assert_eq!(
        row["archived_at"],
        json!("2026-12-03T00:00:00.000Z"),
        "the archive timestamp stays in the local mirror"
    );
}

#[test]
fn archiving_a_never_synced_account_is_rejected() {
    let dir = TempDir::new("archive-pending-create");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({
                "name": "Offline checking",
                "type": "checking",
                "currency": "EUR",
                "opening_balance_minor": 0
            }),
        })
        .expect("create");

    let error = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Update,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({ "archived_at": "2026-12-14T00:00:00.000Z" }),
        })
        .expect_err("an unsynced create cannot be archived");
    assert!(
        matches!(error, StoreError::InvalidPayload(_)),
        "unexpected error: {error:?}"
    );
}
#[test]
fn list_pages_read_every_row_of_a_mirror_larger_than_one_page() {
    let dir = TempDir::new("list-pages");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let ids: Vec<String> = (0..600)
        .map(|index| format!("0194f0a0-0000-7000-8000-{index:012x}"))
        .collect();
    let changes: Vec<RemoteChange> = ids
        .iter()
        .enumerate()
        .map(|(index, id)| RemoteChange {
            seq: i64::try_from(index).expect("index fits") + 1,
            entity: Entity::Account,
            entity_id: id.clone(),
            op: MutationOp::Create,
            version: 1,
            payload: json!({
                "id": id,
                "name": format!("Account {index:03}"),
                "type": "checking",
                "currency": "EUR",
                "institution": null,
                "opening_balance_minor": 0,
                "archived_at": null,
                "version": 1,
                "created_at": format!("2026-01-01T00:{:02}:{:02}.000Z", index / 60, index % 60),
                "updated_at": format!("2026-01-01T00:{:02}:{:02}.000Z", index / 60, index % 60),
                "deleted_at": null
            }),
        })
        .collect();
    store
        .apply_batch(&changes, 600)
        .expect("the large mirror must apply");

    let first = store
        .list_active_page(Entity::Account, 0, 500)
        .expect("the first page must read");
    assert_eq!(first.len(), 500);
    assert_eq!(first[0]["id"], json!(ids[0]));
    assert_eq!(first[499]["id"], json!(ids[499]));

    let second = store
        .list_active_page(Entity::Account, 500, 500)
        .expect("the second page must read");
    assert_eq!(second.len(), 100, "the page holds the remaining rows");
    assert_eq!(second[0]["id"], json!(ids[500]));
    assert_eq!(second[99]["id"], json!(ids[599]));

    let mut all: Vec<String> = first
        .iter()
        .chain(second.iter())
        .map(|row| row["id"].as_str().expect("id").to_string())
        .collect();
    all.sort();
    let mut expected = ids.clone();
    expected.sort();
    assert_eq!(all, expected, "the pages cover every row exactly once");

    assert_eq!(
        store
            .list_active(Entity::Account)
            .expect("default list")
            .len(),
        500,
        "the default list stays a bounded page, not the whole mirror"
    );
}
#[test]
fn fx_rate_is_a_registered_mirror_entity() {
    let entity: Entity = "fx_rate"
        .parse()
        .expect("fx_rate must be a registered mirror entity");
    assert_eq!(entity.as_str(), "fx_rate");
    assert_eq!(entity.table(), "fx_rates");
    assert_eq!(Entity::ALL.len(), 7);
    assert_eq!(Entity::ALL.last().copied(), Some(entity));
    assert_eq!(
        "account"
            .parse::<Entity>()
            .expect("account stays registered"),
        Entity::Account
    );
}

#[test]
fn migration_four_adds_fx_rates_and_rebuilds_the_entity_checks() {
    let dir = TempDir::new("upgrade-v3");
    let mutation_id = "0194f0a0-0000-7000-8000-0000000000b1";
    let conflict_id = "0194f0a0-0000-7000-8000-0000000000b2";
    let profile_id = "0194f0a0-0000-7000-8000-0000000000b3";
    {
        let conn = Connection::open(dir.db()).expect("the fixture must open");
        conn.execute_batch(
            "CREATE TABLE schema_migrations (
                version INTEGER PRIMARY KEY NOT NULL,
                applied_at TEXT NOT NULL
            ) STRICT;",
        )
        .expect("the migration ledger must exist");
        for (index, migration) in schema::MIGRATIONS.iter().take(3).enumerate() {
            conn.execute_batch(migration.sql)
                .expect("the version three DDL must apply");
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
            "INSERT INTO accounts
                (id, name, type, currency, version, created_at, updated_at)
             VALUES (?1, 'Everyday', 'checking', 'EUR', 2,
                     '2026-12-01T00:00:00.000Z', '2026-12-02T00:00:00.000Z')",
            [ACCOUNT_ID],
        )
        .expect("the existing account must be writable");
        conn.execute(
            "INSERT INTO outbox_mutations
                (mutation_id, entity, entity_id, op, base_version, payload, created_at, updated_at)
             VALUES (?1, 'account', ?2, 'update', 1, '{\"name\":\"Main\"}',
                     '2026-12-02T00:00:00.000Z', '2026-12-02T00:00:00.000Z')",
            rusqlite::params![mutation_id, ACCOUNT_ID],
        )
        .expect("the existing outbox row must be writable");
        conn.execute(
            "INSERT INTO conflicts
                (mutation_id, entity, entity_id, op, base_version, server_version,
                 server_payload, reason, created_at, resolved_at)
             VALUES (?1, 'account', ?2, 'update', 1, 2, '{\"name\":\"Theirs\"}',
                     'version_conflict', '2026-12-02T00:00:00.000Z', NULL)",
            rusqlite::params![conflict_id, ACCOUNT_ID],
        )
        .expect("the existing conflict must be writable");
        conn.execute(
            "INSERT INTO profile (id, mode, profile_id, base_currency, created_at)
             VALUES (1, 'local', ?1, 'EUR', '2026-12-01T00:00:00.000Z')",
            [profile_id],
        )
        .expect("the existing profile must be writable");
        conn.execute(
            "UPDATE sync_state
             SET last_seq = 12, bootstrapped_at = NULL, updated_at = '2026-12-02T00:00:00.000Z'
             WHERE id = 1",
            [],
        )
        .expect("the existing cursor must be writable");
    }

    let store = LocalStore::open(dir.db()).expect("the version three database must upgrade");
    assert_eq!(
        store.schema_version().expect("schema version"),
        i64::from(SCHEMA_VERSION),
        "migrations through five must be applied"
    );
    assert_eq!(store.last_seq().expect("cursor"), 12);
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
    assert_eq!(store.pending_count().expect("pending"), 1);
    assert_eq!(store.conflict_count().expect("conflicts"), 1);
    let profile = store.profile().expect("profile").expect("profile");
    assert_eq!(profile.profile_id, profile_id);
    assert_eq!(profile.mode, ProfileMode::Local);
    let pending = store.pending_mutations(10).expect("pending rows");
    assert_eq!(pending[0].mutation_id, mutation_id);
    assert_eq!(pending[0].payload, json!({ "name": "Main" }));
    let conflicts = store.conflicts(10).expect("conflicts");
    assert_eq!(conflicts[0].mutation_id, conflict_id);
    assert_eq!(conflicts[0].reason, "version_conflict");

    drop(store);
    let conn = inspect_connection(&dir.db());
    let tables: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'fx_rates'",
            [],
            |row| row.get(0),
        )
        .expect("the table query must run");
    assert_eq!(tables, 1, "migration four must create fx_rates");

    conn.execute(
        "INSERT INTO fx_rates
            (id, from_currency, to_currency, rate_date, rate_micros, version, created_at, updated_at)
         VALUES (?1, 'EUR', 'USD', '2026-12-01', 1085000, 1,
                 '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')",
        [FX_RATE_ID],
    )
    .expect("a valid fx rate must insert");
    for (id, from, to, date, micros) in [
        (OTHER_FX_RATE_ID, "EUR", "EUR", "2026-12-01", 1_i64),
        (
            "0194f0a0-0000-7000-8000-000000000023",
            "eur",
            "USD",
            "2026-12-01",
            1,
        ),
        (
            "0194f0a0-0000-7000-8000-000000000024",
            "EUR",
            "USD",
            "2026-2-3",
            1,
        ),
        (
            "0194f0a0-0000-7000-8000-000000000025",
            "EUR",
            "USD",
            "2026-12-01",
            0,
        ),
    ] {
        let error = conn
            .execute(
                "INSERT INTO fx_rates
                    (id, from_currency, to_currency, rate_date, rate_micros, version, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, 1,
                         '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')",
                rusqlite::params![id, from, to, date, micros],
            )
            .expect_err("an invalid fx rate must be rejected by the table checks");
        assert!(
            matches!(error, rusqlite::Error::SqliteFailure(_, _)),
            "unexpected error: {error}"
        );
    }

    conn.execute(
        "INSERT INTO outbox_mutations
            (mutation_id, entity, entity_id, op, base_version, payload, created_at, updated_at)
         VALUES (?1, 'fx_rate', ?2, 'create', 0, '{}',
                 '2026-12-03T00:00:00.000Z', '2026-12-03T00:00:00.000Z')",
        rusqlite::params!["0194f0a0-0000-7000-8000-0000000000b4", FX_RATE_ID],
    )
    .expect("the rebuilt outbox check must accept fx_rate");
    conn.execute(
        "INSERT INTO conflicts
            (mutation_id, entity, entity_id, op, base_version, server_version,
             server_payload, reason, created_at, resolved_at)
         VALUES (?1, 'fx_rate', ?2, 'create', 0, NULL, NULL,
                 'duplicate_fx_rate', '2026-12-03T00:00:00.000Z', NULL)",
        rusqlite::params!["0194f0a0-0000-7000-8000-0000000000b5", FX_RATE_ID],
    )
    .expect("the rebuilt conflict check must accept fx_rate");
    let unknown_outbox = conn
        .execute(
            "INSERT INTO outbox_mutations
                (mutation_id, entity, entity_id, op, base_version, payload, created_at, updated_at)
             VALUES (?1, 'invoice', ?2, 'create', 0, '{}',
                     '2026-12-03T00:00:00.000Z', '2026-12-03T00:00:00.000Z')",
            rusqlite::params!["0194f0a0-0000-7000-8000-0000000000b6", FX_RATE_ID],
        )
        .expect_err("the rebuilt outbox check must reject an unknown entity");
    assert!(matches!(
        unknown_outbox,
        rusqlite::Error::SqliteFailure(_, _)
    ));
    let unknown_conflict = conn
        .execute(
            "INSERT INTO conflicts
                (mutation_id, entity, entity_id, op, base_version,
                 server_version, server_payload, reason, created_at, resolved_at)
             VALUES (?1, 'invoice', ?2, 'create', 0, NULL, NULL,
                     'unsupported', '2026-12-03T00:00:00.000Z', NULL)",
            rusqlite::params!["0194f0a0-0000-7000-8000-0000000000b7", FX_RATE_ID],
        )
        .expect_err("the rebuilt conflict check must reject an unknown entity");
    assert!(matches!(
        unknown_conflict,
        rusqlite::Error::SqliteFailure(_, _)
    ));

    let preserved: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM outbox_mutations WHERE mutation_id = ?1 AND entity = 'account'",
            [mutation_id],
            |row| row.get(0),
        )
        .expect("the preserved outbox query must run");
    assert_eq!(preserved, 1, "the rebuild must preserve queued mutations");
    let preserved_conflict: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM conflicts WHERE mutation_id = ?1 AND entity = 'account'",
            [conflict_id],
            |row| row.get(0),
        )
        .expect("the preserved conflict query must run");
    assert_eq!(preserved_conflict, 1, "the rebuild must preserve conflicts");

    let indexes: Vec<String> = conn
        .prepare(
            "SELECT name FROM sqlite_master
             WHERE type = 'index' AND name IN (
                 'ix_fx_rates_deleted_at', 'ux_fx_rates_pair_date',
                 'ix_outbox_mutations_created', 'ix_outbox_mutations_entity_id',
                 'ix_conflicts_pending', 'ix_conflicts_entity_id'
             ) ORDER BY name",
        )
        .expect("the index query must prepare")
        .query_map([], |row| row.get(0))
        .expect("the index query must run")
        .collect::<rusqlite::Result<Vec<String>>>()
        .expect("the index names must be readable");
    assert_eq!(
        indexes.len(),
        6,
        "the rebuilt indexes must exist: {indexes:?}"
    );
}

#[test]
fn migration_five_adds_fx_rate_source_defaulting_to_manual() {
    let dir = TempDir::new("upgrade-v4");
    {
        let conn = Connection::open(dir.db()).expect("the fixture must open");
        conn.execute_batch(
            "CREATE TABLE schema_migrations (
                version INTEGER PRIMARY KEY NOT NULL,
                applied_at TEXT NOT NULL
            ) STRICT;",
        )
        .expect("the migration ledger must exist");
        for (index, migration) in schema::MIGRATIONS.iter().take(4).enumerate() {
            conn.execute_batch(migration.sql)
                .expect("the version four DDL must apply");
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
            "INSERT INTO fx_rates
                (id, from_currency, to_currency, rate_date, rate_micros, version,
                 created_at, updated_at)
             VALUES (?1, 'EUR', 'USD', '2026-12-01', 1085000, 1,
                     '2026-12-01T00:00:00.000Z', '2026-12-02T00:00:00.000Z')",
            [FX_RATE_ID],
        )
        .expect("the v4 fx rate must be writable without source");
    }

    let store = LocalStore::open(dir.db()).expect("the version four database must upgrade");
    assert_eq!(
        store.schema_version().expect("schema version"),
        i64::from(SCHEMA_VERSION)
    );
    let rows = store.list_active(fx_rate_entity()).expect("fx_rates");
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0]["rate_micros"], json!(1_085_000_i64));
    assert_eq!(
        rows[0]["source"],
        json!("manual"),
        "existing rates default to the manual source"
    );
}

#[test]
fn local_fx_rate_source_roundtrips_and_validates() {
    let dir = TempDir::new("write-fx-rate-source");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let entity = fx_rate_entity();
    let created = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Create,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1_085_000_i64,
                "source": "open.er-api.com"
            }),
        })
        .expect("a create with source must write");
    assert_eq!(created.version, 1);
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["source"], json!("open.er-api.com"));
    let pending = store
        .pending_for_entity(entity, FX_RATE_ID)
        .expect("pending lookup")
        .expect("the create must be queued");
    assert_eq!(pending.payload["source"], json!("open.er-api.com"));

    store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Update,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({ "source": "manual", "rate_micros": 1_090_000_i64 }),
        })
        .expect("a source patch must write");
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["source"], json!("manual"));
    assert_eq!(row["rate_micros"], json!(1_090_000_i64));

    for source in [json!(""), json!("x".repeat(41)), json!(5)] {
        let error = store
            .apply_local_write(LocalWriteRequest {
                entity,
                op: MutationOp::Create,
                entity_id: "0194f0a0-0000-7000-8000-0000000000f1".to_string(),
                payload: json!({
                    "from_currency": "USD",
                    "to_currency": "EUR",
                    "rate_date": "2026-12-02",
                    "rate_micros": 900_000_i64,
                    "source": source
                }),
            })
            .expect_err("an invalid source must be rejected");
        assert!(
            error.to_string().contains("source"),
            "the error must name source, got {error}"
        );
    }
}

#[test]
fn bootstrap_requires_and_applies_fx_rates() {
    let missing = json!({
        "accounts": [],
        "categories": [],
        "transactions": [],
        "subscriptions": [],
        "budgets": [],
        "goals": [],
        "last_seq": 1
    });
    assert!(
        serde_json::from_value::<BootstrapResponse>(missing).is_err(),
        "a bootstrap body without fx_rates must not decode"
    );

    let complete = json!({
        "accounts": [],
        "categories": [],
        "transactions": [],
        "subscriptions": [],
        "budgets": [],
        "goals": [],
        "fx_rates": [fx_rate_payload(1, 1_085_000)],
        "last_seq": 6
    });
    let response: BootstrapResponse =
        serde_json::from_value(complete).expect("a complete bootstrap must decode");
    let snapshot: BootstrapSnapshot = response.into();
    let dir = TempDir::new("bootstrap-fx-rates");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .replace_from_bootstrap(&snapshot)
        .expect("the bootstrap must replace the mirror");

    let entity = fx_rate_entity();
    assert_eq!(store.count_active(entity).expect("fx_rates"), 1);
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("the fx rate must be bootstrapped");
    assert_eq!(row["from_currency"], json!("EUR"));
    assert_eq!(row["to_currency"], json!("USD"));
    assert_eq!(row["rate_date"], json!("2026-12-01"));
    assert_eq!(row["rate_micros"], json!(1_085_000));
    assert_eq!(row["version"], json!(1));
    assert_eq!(store.last_seq().expect("cursor"), 6);
}

#[test]
fn pull_applies_fx_rate_create_update_and_delete_same_version_semantics() {
    let dir = TempDir::new("apply-fx-rate");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let entity = fx_rate_entity();

    let created = store
        .apply_batch(
            &[RemoteChange {
                seq: 1,
                entity,
                entity_id: FX_RATE_ID.to_string(),
                op: MutationOp::Create,
                version: 1,
                payload: fx_rate_payload(1, 1_000_000),
            }],
            1,
        )
        .expect("create");
    assert_eq!(created.applied, 1);
    assert_eq!(store.count_active(entity).expect("fx_rates"), 1);

    let same_version = store
        .apply_batch(
            &[RemoteChange {
                seq: 2,
                entity,
                entity_id: FX_RATE_ID.to_string(),
                op: MutationOp::Update,
                version: 1,
                payload: fx_rate_payload(1, 1_100_000),
            }],
            2,
        )
        .expect("same version update");
    assert_eq!(same_version.applied, 1);
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("row");
    assert_eq!(
        row["rate_micros"],
        json!(1_100_000),
        "an equal version is server-authoritative"
    );

    store
        .apply_batch(
            &[RemoteChange {
                seq: 3,
                entity,
                entity_id: FX_RATE_ID.to_string(),
                op: MutationOp::Update,
                version: 2,
                payload: fx_rate_payload(2, 1_200_000),
            }],
            3,
        )
        .expect("newer update");
    let stale = store
        .apply_batch(
            &[RemoteChange {
                seq: 4,
                entity,
                entity_id: FX_RATE_ID.to_string(),
                op: MutationOp::Update,
                version: 1,
                payload: fx_rate_payload(1, 999_999),
            }],
            4,
        )
        .expect("stale update");
    assert_eq!(stale.applied, 0);
    assert_eq!(stale.skipped, 1);
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("row");
    assert_eq!(row["rate_micros"], json!(1_200_000));
    assert_eq!(row["version"], json!(2));

    let mut deleted_payload = fx_rate_payload(3, 1_200_000);
    deleted_payload["deleted_at"] = json!("2026-12-10T00:00:00.000Z");
    let deleted = store
        .apply_batch(
            &[RemoteChange {
                seq: 5,
                entity,
                entity_id: FX_RATE_ID.to_string(),
                op: MutationOp::Delete,
                version: 3,
                payload: deleted_payload,
            }],
            5,
        )
        .expect("delete");
    assert_eq!(deleted.applied, 1);
    assert_eq!(store.count_active(entity).expect("active"), 0);
    let tombstone = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("the tombstone must stay on disk");
    assert_eq!(tombstone["deleted_at"], json!("2026-12-10T00:00:00.000Z"));
    assert_eq!(tombstone["version"], json!(3));
}

#[test]
fn a_push_conflict_for_fx_rate_lands_in_the_conflict_store() {
    let dir = TempDir::new("push-conflict-fx-rate");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let entity = fx_rate_entity();
    let created = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Create,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1_085_000_i64
            }),
        })
        .expect("create fx rate");
    let server_payload = fx_rate_payload(2, 1_200_000);
    let outcome = store
        .apply_push_result(
            &[],
            &[PushConflict {
                mutation_id: created.mutation_id.clone(),
                server_version: Some(2),
                server_payload: Some(server_payload.clone()),
                reason: "duplicate_fx_rate".to_string(),
            }],
        )
        .expect("the fx_rate conflict must be recorded");
    assert_eq!(
        outcome,
        PushOutcome {
            applied: 0,
            conflicts: 1
        }
    );
    assert_eq!(store.pending_count().expect("pending"), 0);
    assert_eq!(store.conflict_count().expect("conflicts"), 1);
    let conflicts = store.conflicts(10).expect("conflict list");
    assert_eq!(conflicts.len(), 1);
    let conflict = &conflicts[0];
    assert_eq!(conflict.mutation_id, created.mutation_id);
    assert_eq!(conflict.entity, entity);
    assert_eq!(conflict.entity_id, FX_RATE_ID);
    assert_eq!(conflict.op, MutationOp::Create);
    assert_eq!(conflict.base_version, 0);
    assert_eq!(conflict.server_version, Some(2));
    assert_eq!(conflict.server_payload, Some(server_payload));
    assert_eq!(conflict.reason, "duplicate_fx_rate");
    assert!(conflict.resolved_at.is_none());
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("the optimistic row stays");
    assert_eq!(row["version"], json!(1));
}

#[test]
fn local_fx_rate_writes_validate_fields_and_queue_partial_payloads() {
    let dir = TempDir::new("write-fx-rate");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let entity = fx_rate_entity();
    let create_payload = json!({
        "from_currency": "EUR",
        "to_currency": "USD",
        "rate_date": "2026-12-01",
        "rate_micros": 1_085_000_i64
    });
    let created = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Create,
            entity_id: FX_RATE_ID.to_string(),
            payload: create_payload.clone(),
        })
        .expect("a valid create must write");
    assert_eq!(created.version, 1);
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("the created fx rate must exist");
    assert_eq!(row["from_currency"], json!("EUR"));
    assert_eq!(row["to_currency"], json!("USD"));
    assert_eq!(row["rate_date"], json!("2026-12-01"));
    assert_eq!(row["rate_micros"], json!(1_085_000_i64));
    assert_eq!(row["version"], json!(1));
    assert_eq!(row["deleted_at"], Value::Null);
    let pending = store
        .pending_for_entity(entity, FX_RATE_ID)
        .expect("pending lookup")
        .expect("the create must be queued");
    assert_eq!(pending.op, MutationOp::Create);
    assert_eq!(pending.base_version, 0);
    assert_eq!(
        pending.payload, create_payload,
        "the create outbox carries the API fields without the mirror-managed keys"
    );

    store
        .apply_push_result(
            &[AppliedPush {
                mutation_id: created.mutation_id.clone(),
                entity_id: FX_RATE_ID.to_string(),
                version: 1,
            }],
            &[],
        )
        .expect("the create must land on the server");
    assert_eq!(store.pending_count().expect("pending"), 0);

    let updated = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Update,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({ "rate_micros": 1_090_000_i64 }),
        })
        .expect("a partial update must write");
    assert_eq!(updated.version, 2);
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["rate_micros"], json!(1_090_000_i64));
    assert_eq!(
        row["from_currency"],
        json!("EUR"),
        "the fields a patch omits keep their value"
    );
    let pending = store
        .pending_for_entity(entity, FX_RATE_ID)
        .expect("pending lookup")
        .expect("the update must queue");
    assert_eq!(pending.mutation_id, updated.mutation_id);
    assert_eq!(pending.op, MutationOp::Update);
    assert_eq!(pending.base_version, 1);
    assert_eq!(
        pending.payload,
        json!({ "rate_micros": 1_090_000_i64 }),
        "a partial update queues only the fields it set"
    );

    let coalesced = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Update,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({ "rate_date": "2026-12-02" }),
        })
        .expect("a second edit must coalesce");
    assert_eq!(coalesced.version, 2);
    assert_eq!(coalesced.mutation_id, updated.mutation_id);
    let pending = store
        .pending_for_entity(entity, FX_RATE_ID)
        .expect("pending lookup")
        .expect("the coalesced update must exist");
    assert_eq!(
        pending.payload,
        json!({ "rate_micros": 1_090_000_i64, "rate_date": "2026-12-02" })
    );

    store
        .apply_push_result(
            &[AppliedPush {
                mutation_id: coalesced.mutation_id.clone(),
                entity_id: FX_RATE_ID.to_string(),
                version: 2,
            }],
            &[],
        )
        .expect("the applied server version must land");
    let edited = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Update,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({ "from_currency": "GBP" }),
        })
        .expect("the next edit must write");
    assert_eq!(edited.version, 3);
    let pending = store
        .pending_for_entity(entity, FX_RATE_ID)
        .expect("pending lookup")
        .expect("the new update must queue");
    assert_eq!(pending.base_version, 2);
    assert_eq!(pending.payload, json!({ "from_currency": "GBP" }));

    let deleted = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Delete,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({}),
        })
        .expect("a delete must write");
    assert_eq!(deleted.version, 3);
    assert_eq!(store.count_active(entity).expect("active"), 0);
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("the tombstone must stay");
    assert!(row["deleted_at"].as_str().is_some());
    let pending = store
        .pending_for_entity(entity, FX_RATE_ID)
        .expect("pending lookup")
        .expect("the delete must replace the update");
    assert_eq!(pending.op, MutationOp::Delete);
    assert_eq!(pending.base_version, 2);
}

#[test]
fn invalid_fx_rate_payloads_are_rejected_without_touching_the_mirror_or_outbox() {
    let dir = TempDir::new("write-fx-rate-invalid");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let entity = fx_rate_entity();

    let invalid_creates: Vec<(&str, Value)> = vec![
        ("missing all fields", json!({})),
        (
            "same currencies",
            json!({
                "from_currency": "EUR",
                "to_currency": "EUR",
                "rate_date": "2026-12-01",
                "rate_micros": 1_000_000_i64
            }),
        ),
        (
            "lowercase code",
            json!({
                "from_currency": "eur",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1_000_000_i64
            }),
        ),
        (
            "code too long",
            json!({
                "from_currency": "ABCDEFGHIJK",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1_000_000_i64
            }),
        ),
        (
            "symbol in code",
            json!({
                "from_currency": "EU$",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1_000_000_i64
            }),
        ),
        (
            "null from currency",
            json!({
                "from_currency": null,
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1_000_000_i64
            }),
        ),
        (
            "impossible calendar date",
            json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-02-30",
                "rate_micros": 1_000_000_i64
            }),
        ),
        (
            "non padded date",
            json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-2-3",
                "rate_micros": 1_000_000_i64
            }),
        ),
        (
            "zero rate",
            json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 0
            }),
        ),
        (
            "negative rate",
            json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": -5
            }),
        ),
        (
            "fractional rate",
            json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1.5
            }),
        ),
        (
            "string rate",
            json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": "1000000"
            }),
        ),
        (
            "rate above i64",
            json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 9_223_372_036_854_775_808_u64
            }),
        ),
    ];
    for (label, payload) in invalid_creates {
        let error = store
            .apply_local_write(LocalWriteRequest {
                entity,
                op: MutationOp::Create,
                entity_id: FX_RATE_ID.to_string(),
                payload,
            })
            .expect_err("an invalid fx rate create must be rejected");
        assert!(
            matches!(error, StoreError::InvalidPayload(_)),
            "{label}: unexpected error: {error:?}"
        );
        assert_eq!(
            store.count_active(entity).expect("active"),
            0,
            "{label}: no row may be written"
        );
        assert_eq!(
            store.pending_count().expect("pending"),
            0,
            "{label}: no mutation may be queued"
        );
    }

    let created = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Create,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1_085_000_i64
            }),
        })
        .expect("a valid create must write");
    let before_pending = store
        .pending_for_entity(entity, FX_RATE_ID)
        .expect("pending lookup")
        .expect("the create stays queued");

    let invalid_updates: Vec<(&str, Value)> = vec![
        ("effective pair equals", json!({ "to_currency": "EUR" })),
        ("lowercase update", json!({ "from_currency": "usd" })),
        ("zero rate update", json!({ "rate_micros": 0 })),
        ("bad date update", json!({ "rate_date": "2026-02-30" })),
        ("null update", json!({ "from_currency": null })),
    ];
    for (label, payload) in invalid_updates {
        let error = store
            .apply_local_write(LocalWriteRequest {
                entity,
                op: MutationOp::Update,
                entity_id: FX_RATE_ID.to_string(),
                payload,
            })
            .expect_err("an invalid fx rate update must be rejected");
        assert!(
            matches!(error, StoreError::InvalidPayload(_)),
            "{label}: unexpected error: {error:?}"
        );
    }
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("the row must survive");
    assert_eq!(row["from_currency"], json!("EUR"));
    assert_eq!(row["to_currency"], json!("USD"));
    assert_eq!(row["rate_date"], json!("2026-12-01"));
    assert_eq!(row["rate_micros"], json!(1_085_000_i64));
    assert_eq!(row["version"], json!(1));
    assert_eq!(store.pending_count().expect("pending"), 1);
    let pending = store
        .pending_for_entity(entity, FX_RATE_ID)
        .expect("pending lookup")
        .expect("the create stays queued");
    assert_eq!(pending.mutation_id, before_pending.mutation_id);
    assert_eq!(pending.payload, before_pending.payload);
    assert_eq!(created.version, 1);

    let valid = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Update,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({ "from_currency": "GBP" }),
        })
        .expect("a single side update to a distinct pair is valid");
    assert_eq!(
        valid.version, 1,
        "an update over a pending create stays at the create version"
    );
    let row = store
        .entity_json(entity, FX_RATE_ID)
        .expect("read")
        .expect("row");
    assert_eq!(row["from_currency"], json!("GBP"));
    assert_eq!(row["to_currency"], json!("USD"));
    assert_eq!(row["version"], json!(1));
    let pending = store
        .pending_for_entity(entity, FX_RATE_ID)
        .expect("pending lookup")
        .expect("the coalesced create stays queued");
    assert_eq!(pending.op, MutationOp::Create);
    assert_eq!(pending.base_version, 0);
    assert_eq!(pending.payload["from_currency"], json!("GBP"));
    assert_eq!(pending.payload["to_currency"], json!("USD"));
}

#[test]
fn migration_six_widens_currencies_and_adds_framework_columns() {
    let dir = TempDir::new("upgrade-v5");
    {
        let conn = Connection::open(dir.db()).expect("the fixture must open");
        conn.execute_batch(
            "CREATE TABLE schema_migrations (
                version INTEGER PRIMARY KEY NOT NULL,
                applied_at TEXT NOT NULL
            ) STRICT;",
        )
        .expect("the migration ledger must exist");
        for (index, migration) in schema::MIGRATIONS.iter().take(5).enumerate() {
            conn.execute_batch(migration.sql)
                .expect("the version five DDL must apply");
            conn.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
                rusqlite::params![
                    i64::from(migration.version),
                    format!("2026-12-0{}T00:00:00.000Z", index + 1)
                ],
            )
            .expect("the migration row must be recorded");
        }
        conn.execute_batch(
            "INSERT INTO profile (id, mode, profile_id, base_currency, created_at)
             VALUES (1, 'local', '0194f0a0-0000-7000-8000-0000000000f1', 'EUR', '2026-12-01T00:00:00.000Z');
             INSERT INTO accounts (id, name, type, currency, opening_balance_minor, version,
                 created_at, updated_at)
             VALUES ('0194f0a0-0000-7000-8000-000000000001', 'Cash', 'cash', 'EUR', 0, 1,
                 '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z');
             INSERT INTO categories (id, name, kind, version, created_at, updated_at)
             VALUES ('0194f0a0-0000-7000-8000-000000000003', 'Groceries', 'expense', 1,
                 '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z');
             INSERT INTO transactions (id, account_id, date, amount_minor, currency, version,
                 created_at, updated_at)
             VALUES ('0194f0a0-0000-7000-8000-000000000004',
                 '0194f0a0-0000-7000-8000-000000000001', '2026-12-01', -1250, 'EUR', 1,
                 '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z');
             INSERT INTO budgets (id, category_id, period, amount_minor, currency, rollover,
                 version, created_at, updated_at)
             VALUES ('0194f0a0-0000-7000-8000-000000000032', NULL, 'year', 30000, 'EUR', 0, 1,
                 '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z');
             INSERT INTO goals (id, name, target_minor, currency, target_date, account_id,
                 version, created_at, updated_at)
             VALUES ('0194f0a0-0000-7000-8000-000000000033', 'Car', 500000, 'EUR', '2027-06-01',
                 '0194f0a0-0000-7000-8000-000000000001', 1,
                 '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z');
             INSERT INTO fx_rates (id, from_currency, to_currency, rate_date, rate_micros, source,
                 version, created_at, updated_at)
             VALUES ('0194f0a0-0000-7000-8000-000000000021', 'EUR', 'USD', '2026-12-01', 1085000,
                 'manual', 1, '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z');",
        )
        .expect("the version five rows must write");
    }

    let mut store = LocalStore::open(dir.db()).expect("the version five database must upgrade");
    assert_eq!(
        store.schema_version().expect("schema version"),
        i64::from(SCHEMA_VERSION)
    );
    assert_eq!(
        store.profile().expect("profile").expect("profile").base_currency,
        "EUR"
    );
    let category = store
        .entity_json(Entity::Category, CATEGORY_ID)
        .expect("read")
        .expect("category");
    assert_eq!(category["bucket"], json!(null));
    let transaction = store
        .entity_json(Entity::Transaction, TRANSACTION_ID)
        .expect("read")
        .expect("transaction");
    assert_eq!(transaction["transfer_id"], json!(null));
    let goal = store
        .entity_json(Entity::Goal, "0194f0a0-0000-7000-8000-000000000033")
        .expect("read")
        .expect("goal");
    assert_eq!(goal["priority"], json!(100));
    let budget = store
        .entity_json(Entity::Budget, "0194f0a0-0000-7000-8000-000000000032")
        .expect("read")
        .expect("budget");
    assert_eq!(budget["period"], json!("year"));

    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: OTHER_ACCOUNT_ID.to_string(),
            payload: json!({
                "name": "Fondo",
                "type": "savings",
                "currency": "USDC",
                "institution": null,
                "opening_balance_minor": 0,
                "archived_at": null
            }),
        })
        .expect("a USDC account must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Transaction,
            op: MutationOp::Create,
            entity_id: "0194f0a0-0000-7000-8000-000000000044".to_string(),
            payload: json!({
                "account_id": OTHER_ACCOUNT_ID,
                "date": "2026-12-02",
                "amount_minor": 155_800,
                "currency": "USDC",
                "source": "manual"
            }),
        })
        .expect("a USDC transaction must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Budget,
            op: MutationOp::Create,
            entity_id: "0194f0a0-0000-7000-8000-000000000043".to_string(),
            payload: json!({
                "category_id": null,
                "period": "week",
                "amount_minor": 1_200,
                "currency": "USDC",
                "rollover": false
            }),
        })
        .expect("a weekly budget must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Category,
            op: MutationOp::Create,
            entity_id: "0194f0a0-0000-7000-8000-000000000045".to_string(),
            payload: json!({
                "parent_id": null,
                "name": "Ocio",
                "kind": "expense",
                "color": null,
                "bucket": "wants"
            }),
        })
        .expect("a category bucket must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Goal,
            op: MutationOp::Create,
            entity_id: "0194f0a0-0000-7000-8000-000000000046".to_string(),
            payload: json!({
                "name": "Meta",
                "target_minor": 240_000,
                "currency": "USDC",
                "target_date": "2027-01-31",
                "account_id": OTHER_ACCOUNT_ID,
                "priority": 7
            }),
        })
        .expect("a goal with priority must write");
    let goal = store
        .entity_json(Entity::Goal, "0194f0a0-0000-7000-8000-000000000046")
        .expect("read")
        .expect("goal");
    assert_eq!(goal["priority"], json!(7));
    let category = store
        .entity_json(Entity::Category, "0194f0a0-0000-7000-8000-000000000045")
        .expect("read")
        .expect("category");
    assert_eq!(category["bucket"], json!("wants"));
    let pending = store
        .pending_for_entity(Entity::Goal, "0194f0a0-0000-7000-8000-000000000046")
        .expect("pending")
        .expect("goal create queued");
    assert_eq!(pending.payload["priority"], json!(7));
}

#[test]
fn migration_seven_adds_subscription_direction_defaulting_to_expense() {
    let dir = TempDir::new("upgrade-v6");
    {
        let conn = Connection::open(dir.db()).expect("the fixture must open");
        conn.execute_batch(
            "CREATE TABLE schema_migrations (
                version INTEGER PRIMARY KEY NOT NULL,
                applied_at TEXT NOT NULL
            ) STRICT;",
        )
        .expect("the migration ledger must exist");
        for (index, migration) in schema::MIGRATIONS.iter().take(6).enumerate() {
            conn.execute_batch(migration.sql)
                .expect("the version six DDL must apply");
            conn.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
                rusqlite::params![
                    i64::from(migration.version),
                    format!("2026-12-0{}T00:00:00.000Z", index + 1)
                ],
            )
            .expect("the migration row must be recorded");
        }
        conn.execute_batch(
            "INSERT INTO profile (id, mode, profile_id, base_currency, created_at)
             VALUES (1, 'local', '0194f0a0-0000-7000-8000-0000000000f1', 'EUR', '2026-12-01T00:00:00.000Z');
             INSERT INTO accounts (id, name, type, currency, opening_balance_minor, version,
                 created_at, updated_at)
             VALUES ('0194f0a0-0000-7000-8000-000000000001', 'Cash', 'cash', 'EUR', 0, 1,
                 '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z');
             INSERT INTO transactions (id, account_id, date, amount_minor, currency, version,
                 created_at, updated_at)
             VALUES ('0194f0a0-0000-7000-8000-000000000004',
                 '0194f0a0-0000-7000-8000-000000000001', '2026-12-01', -1250, 'EUR', 1,
                 '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z');
             INSERT INTO subscriptions
                 (id, merchant, amount_minor, currency, cadence, next_renewal, status,
                  confidence, version, created_at, updated_at)
             VALUES ('0194f0a0-0000-7000-8000-000000000031', 'Streaming', 999, 'EUR',
                 'monthly', '2026-12-20', 'confirmed', 80, 1,
                 '2026-12-03T00:00:00.000Z', '2026-12-03T00:00:00.000Z');",
        )
        .expect("the version six rows must write");
    }

    let mut store = LocalStore::open(dir.db()).expect("the version six database must upgrade");
    assert_eq!(SCHEMA_VERSION, 7);
    assert_eq!(
        store.schema_version().expect("schema version"),
        i64::from(SCHEMA_VERSION)
    );
    let subscription = store
        .entity_json(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("read")
        .expect("subscription");
    assert_eq!(
        subscription["direction"],
        json!("expense"),
        "existing subscriptions default to expense"
    );
    assert_eq!(subscription["merchant"], json!("Streaming"));
    assert_eq!(subscription["amount_minor"], json!(999));
    assert_eq!(subscription["currency"], json!("EUR"));
    assert_eq!(subscription["cadence"], json!("monthly"));
    assert_eq!(subscription["next_renewal"], json!("2026-12-20"));
    assert_eq!(subscription["status"], json!("confirmed"));
    assert_eq!(subscription["confidence"], json!(80));
    let account = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("account");
    assert_eq!(account["name"], json!("Cash"));
    let transaction = store
        .entity_json(Entity::Transaction, TRANSACTION_ID)
        .expect("read")
        .expect("transaction");
    assert_eq!(transaction["amount_minor"], json!(-1250));
    let profile = store.profile().expect("profile").expect("profile");
    assert_eq!(profile.base_currency, "EUR");

    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Subscription,
            op: MutationOp::Update,
            entity_id: SUBSCRIPTION_ID.to_string(),
            payload: json!({ "direction": "income" }),
        })
        .expect("the upgraded table must accept income");
    let subscription = store
        .entity_json(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("read")
        .expect("subscription");
    assert_eq!(subscription["direction"], json!("income"));
}

#[test]
fn local_subscription_direction_roundtrips_and_rejects_invalid_values() {
    let dir = TempDir::new("write-subscription-direction");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let created = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Subscription,
            op: MutationOp::Create,
            entity_id: SUBSCRIPTION_ID.to_string(),
            payload: json!({
                "merchant": "Salary",
                "amount_minor": 250_000,
                "currency": "USDC",
                "cadence": "monthly",
                "direction": "income",
                "next_renewal": "2026-12-31",
                "status": "confirmed",
                "confidence": 90
            }),
        })
        .expect("an income subscription in USDC must write");
    assert_eq!(created.version, 1);
    let row = store
        .entity_json(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("read")
        .expect("subscription");
    assert_eq!(row["direction"], json!("income"));
    assert_eq!(row["currency"], json!("USDC"));
    assert_eq!(row["cadence"], json!("monthly"));
    let pending = store
        .pending_for_entity(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("pending lookup")
        .expect("the create must be queued");
    assert_eq!(pending.payload["direction"], json!("income"));
    assert_eq!(pending.payload["currency"], json!("USDC"));
    assert_eq!(pending.payload["cadence"], json!("monthly"));

    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Subscription,
            op: MutationOp::Update,
            entity_id: SUBSCRIPTION_ID.to_string(),
            payload: json!({ "direction": "expense" }),
        })
        .expect("a direction patch must write");
    let row = store
        .entity_json(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("read")
        .expect("subscription");
    assert_eq!(row["direction"], json!("expense"));
    let pending = store
        .pending_for_entity(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("pending lookup")
        .expect("the create stays queued");
    assert_eq!(pending.op, MutationOp::Create);
    assert_eq!(pending.payload["direction"], json!("expense"));

    let invalid_id = "0194f0a0-0000-7000-8000-000000000032";
    let error = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Subscription,
            op: MutationOp::Create,
            entity_id: invalid_id.to_string(),
            payload: json!({
                "merchant": "Refund",
                "amount_minor": 1_000,
                "currency": "EUR",
                "cadence": "monthly",
                "direction": "transfer",
                "next_renewal": "2026-12-31",
                "status": "confirmed",
                "confidence": 50
            }),
        })
        .expect_err("an invalid direction must be rejected");
    assert!(
        matches!(error, StoreError::Sqlite(_)),
        "expected a SQLite CHECK failure, got {error:?}"
    );
    assert!(
        error.to_string().contains("CHECK constraint failed"),
        "the CHECK constraint must reject the direction, got {error}"
    );
    assert!(store
        .entity_json(Entity::Subscription, invalid_id)
        .expect("read")
        .is_none());

    let error = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Subscription,
            op: MutationOp::Update,
            entity_id: SUBSCRIPTION_ID.to_string(),
            payload: json!({ "direction": "transfer" }),
        })
        .expect_err("an invalid direction patch must be rejected");
    assert!(
        error.to_string().contains("CHECK constraint failed"),
        "the CHECK constraint must reject the patched direction, got {error}"
    );
    let row = store
        .entity_json(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("read")
        .expect("subscription");
    assert_eq!(row["direction"], json!("expense"));
    let pending = store
        .pending_for_entity(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("pending lookup")
        .expect("the create stays queued");
    assert_eq!(pending.payload["direction"], json!("expense"));
}

#[test]
fn set_base_currency_keeps_the_untouched_seeded_account_in_sync() {
    let dir = TempDir::new("seed-currency-sync");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store.init_local_profile("EUR").expect("init");
    let accounts = store.list_active(Entity::Account).expect("accounts");
    assert_eq!(accounts.len(), 1);
    assert_eq!(accounts[0]["currency"], json!("EUR"));
    let seeded_id = accounts[0]["id"].as_str().expect("id").to_string();

    store.set_base_currency("USD").expect("set base currency");
    let account = store
        .entity_json(Entity::Account, &seeded_id)
        .expect("read")
        .expect("account");
    assert_eq!(
        account["currency"],
        json!("USD"),
        "the untouched seeded Cash account follows the new base currency"
    );
    assert_eq!(account["version"], json!(1), "the pending create stays at version 1");
    let pending = store
        .pending_for_entity(Entity::Account, &seeded_id)
        .expect("pending")
        .expect("seeded create queued");
    assert_eq!(pending.op, MutationOp::Create);
    assert_eq!(pending.payload["currency"], json!("USD"));

    // Once the account has a transaction it is no longer the untouched seed.
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Transaction,
            op: MutationOp::Create,
            entity_id: "0194f0a0-0000-7000-8000-0000000000a9".to_string(),
            payload: json!({
                "account_id": seeded_id,
                "date": "2026-12-02",
                "amount_minor": -500,
                "currency": "USD",
                "source": "manual"
            }),
        })
        .expect("transaction");
    store.set_base_currency("EUR").expect("set base currency back");
    let account = store
        .entity_json(Entity::Account, &seeded_id)
        .expect("read")
        .expect("account");
    assert_eq!(account["currency"], json!("USD"));
}
