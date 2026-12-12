//! Behavioural tests against temporary databases.

use std::fs;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};

use rusqlite::Connection;
use serde_json::{json, Value};
use uuid::Uuid;

use super::*;

const ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000001";
const OTHER_ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000002";
const CATEGORY_ID: &str = "0194f0a0-0000-7000-8000-000000000003";
const TRANSACTION_ID: &str = "0194f0a0-0000-7000-8000-000000000004";

static NEXT: AtomicU64 = AtomicU64::new(0);

/// A temporary directory that removes itself, and its WAL files, on drop.
struct TempDir {
    path: PathBuf,
}

impl TempDir {
    fn new(label: &str) -> Self {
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

    let conn = Connection::open(dir.db()).expect("the database must reopen for inspection");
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
            "goals",
            "outbox_mutations",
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
        "ix_outbox_mutations_created",
        "ix_transactions_account_id",
        "ix_transactions_deleted_at",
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

    let conn = Connection::open(dir.db()).expect("inspect");
    let migrations: i64 = conn
        .query_row("SELECT COUNT(*) FROM schema_migrations", [], |row| {
            row.get(0)
        })
        .expect("migration rows");
    assert_eq!(migrations, 1);
    let states: i64 = conn
        .query_row("SELECT COUNT(*) FROM sync_state", [], |row| row.get(0))
        .expect("cursor rows");
    assert_eq!(states, 1);
}

#[test]
fn a_newer_schema_version_is_rejected() {
    let dir = TempDir::new("future");
    drop(LocalStore::open(dir.db()).expect("the fixture database must open"));

    let conn = Connection::open(dir.db()).expect("inspect");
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
                supported: 1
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
fn updates_apply_only_when_the_incoming_version_is_newer() {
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

    let duplicate = store
        .apply_batch(&[account_change(2, MutationOp::Update, 2, "Duplicate")], 2)
        .expect("duplicate");
    assert_eq!(
        duplicate,
        BatchOutcome {
            applied: 0,
            skipped: 1,
            last_seq: 2
        }
    );

    let stale = store
        .apply_batch(&[account_change(3, MutationOp::Update, 1, "Stale")], 3)
        .expect("stale");
    assert_eq!(
        stale,
        BatchOutcome {
            applied: 0,
            skipped: 1,
            last_seq: 3
        }
    );

    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["name"], json!("Updated"));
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
fn replaying_a_batch_is_idempotent() {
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
    let second = store.apply_batch(&changes, 2).expect("replay");
    assert_eq!(
        second,
        BatchOutcome {
            applied: 0,
            skipped: 2,
            last_seq: 2
        }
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
