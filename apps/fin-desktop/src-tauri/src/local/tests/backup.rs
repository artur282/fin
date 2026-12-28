//! Local backup export, validation and atomic restore.

use serde_json::{json, Value};

use super::{
    account_payload, fx_rate_entity, inspect_connection, TempDir, ACCOUNT_ID, CATEGORY_ID,
    CHILD_CATEGORY_ID, FX_RATE_ID, TRANSACTION_ID,
};
use crate::{
    decrypt_backup_envelope, encrypt_backup_envelope, Entity, LocalStore, LocalWriteRequest,
    MutationOp, ProfileMode, StoreError, LIST_LIMIT, MAX_BACKUP_BYTES, NOT_LOCAL_PROFILE_MESSAGE,
};

const SUBSCRIPTION_ID: &str = "0194f0a0-0000-7000-8000-000000000031";
const BUDGET_ID: &str = "0194f0a0-0000-7000-8000-000000000032";
const GOAL_ID: &str = "0194f0a0-0000-7000-8000-000000000033";
const PROFILE_ID: &str = "0194f0a0-0000-7000-8000-000000000034";
const FX_RATE_LATE_ID: &str = "0194f0a0-0000-7000-8000-000000000036";
const FX_RATE_TIE_ID: &str = "0194f0a0-0000-7000-8000-000000000037";

fn local_store(dir: &TempDir, currency: &str) -> LocalStore {
    let mut store = LocalStore::open(dir.db()).expect("open");
    store.init_local_profile(currency).expect("local profile");
    store
}

fn backup_ledger(store: &mut LocalStore) {
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({
                "name": "Everyday",
                "type": "checking",
                "currency": "EUR",
                "institution": "Bank",
                "opening_balance_minor": 0,
                "archived_at": null
            }),
        })
        .expect("the account must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Category,
            op: MutationOp::Create,
            entity_id: CATEGORY_ID.to_string(),
            payload: json!({ "parent_id": null, "name": "Groceries", "kind": "expense", "color": null }),
        })
        .expect("the parent category must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Category,
            op: MutationOp::Create,
            entity_id: CHILD_CATEGORY_ID.to_string(),
            payload: json!({
                "parent_id": CATEGORY_ID,
                "name": "Bakery",
                "kind": "expense",
                "color": null
            }),
        })
        .expect("the child category must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Transaction,
            op: MutationOp::Create,
            entity_id: TRANSACTION_ID.to_string(),
            payload: json!({
                "account_id": ACCOUNT_ID,
                "date": "2026-12-02",
                "amount_minor": -1_250,
                "currency": "EUR",
                "counterparty": "Bakery",
                "description": null,
                "category_id": CHILD_CATEGORY_ID,
                "notes": null,
                "source": "desktop",
                "external_id": null
            }),
        })
        .expect("the transaction must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Subscription,
            op: MutationOp::Create,
            entity_id: SUBSCRIPTION_ID.to_string(),
            payload: json!({
                "merchant": "Streaming",
                "amount_minor": 999,
                "currency": "EUR",
                "cadence": "monthly",
                "next_renewal": "2026-12-20",
                "status": "confirmed",
                "confidence": 80
            }),
        })
        .expect("the subscription must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Budget,
            op: MutationOp::Create,
            entity_id: BUDGET_ID.to_string(),
            payload: json!({
                "category_id": CATEGORY_ID,
                "period": "month",
                "amount_minor": 50_000,
                "currency": "EUR",
                "rollover": true
            }),
        })
        .expect("the budget must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Goal,
            op: MutationOp::Create,
            entity_id: GOAL_ID.to_string(),
            payload: json!({
                "name": "Trip",
                "target_minor": 100_000,
                "currency": "EUR",
                "target_date": "2027-06-01",
                "account_id": ACCOUNT_ID
            }),
        })
        .expect("the goal must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: fx_rate_entity(),
            op: MutationOp::Create,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-06",
                "rate_micros": 1_085_000_i64
            }),
        })
        .expect("the fx rate must write");
}

/// One complete, valid document with a parent and a child category.
fn backup_document() -> Value {
    json!({
        "app": "fin",
        "kind": "fin-local-backup",
        "schema_version": 1,
        "exported_at": "2026-12-14T10:00:00.000Z",
        "app_version": "0.1.3",
        "profile": { "profile_id": PROFILE_ID, "base_currency": "USD" },
        "accounts": [{
            "id": ACCOUNT_ID,
            "name": "Everyday",
            "type": "checking",
            "currency": "EUR",
            "institution": "Bank",
            "opening_balance_minor": 0,
            "archived_at": null,
            "version": 1,
            "created_at": "2026-12-01T00:00:00.000Z",
            "updated_at": "2026-12-01T00:00:00.000Z"
        }],
        "categories": [
            {
                "id": CATEGORY_ID,
                "parent_id": null,
                "name": "Groceries",
                "kind": "expense",
                "color": null,
                "version": 1,
                "created_at": "2026-12-01T00:00:00.000Z",
                "updated_at": "2026-12-01T00:00:00.000Z"
            },
            {
                "id": CHILD_CATEGORY_ID,
                "parent_id": CATEGORY_ID,
                "name": "Bakery",
                "kind": "expense",
                "color": null,
                "version": 1,
                "created_at": "2026-12-01T00:00:01.000Z",
                "updated_at": "2026-12-01T00:00:01.000Z"
            }
        ],
        "transactions": [{
            "id": TRANSACTION_ID,
            "account_id": ACCOUNT_ID,
            "date": "2026-12-02",
            "amount_minor": -1_250,
            "currency": "EUR",
            "counterparty": "Bakery",
            "description": null,
            "category_id": CHILD_CATEGORY_ID,
            "notes": null,
            "source": "manual",
            "external_id": null,
            "version": 1,
            "created_at": "2026-12-02T00:00:00.000Z",
            "updated_at": "2026-12-02T00:00:00.000Z"
        }],
        "subscriptions": [{
            "id": SUBSCRIPTION_ID,
            "merchant": "Streaming",
            "amount_minor": 999,
            "currency": "EUR",
            "cadence": "monthly",
            "direction": "expense",
            "next_renewal": "2026-12-20",
            "status": "confirmed",
            "confidence": 80,
            "version": 1,
            "created_at": "2026-12-03T00:00:00.000Z",
            "updated_at": "2026-12-03T00:00:00.000Z"
        }],
        "budgets": [{
            "id": BUDGET_ID,
            "category_id": CATEGORY_ID,
            "period": "month",
            "amount_minor": 50_000,
            "currency": "EUR",
            "rollover": true,
            "version": 1,
            "created_at": "2026-12-04T00:00:00.000Z",
            "updated_at": "2026-12-04T00:00:00.000Z"
        }],
        "goals": [{
            "id": GOAL_ID,
            "name": "Trip",
            "target_minor": 100_000,
            "currency": "EUR",
            "target_date": "2027-06-01",
            "account_id": ACCOUNT_ID,
            "version": 1,
            "created_at": "2026-12-05T00:00:00.000Z",
            "updated_at": "2026-12-05T00:00:00.000Z"
        }],
        "fx_rates": [{
            "id": FX_RATE_ID,
            "from_currency": "EUR",
            "to_currency": "USD",
            "rate_date": "2026-12-06",
            "rate_micros": 1_085_000_i64,
            "version": 1,
            "created_at": "2026-12-06T00:00:00.000Z",
            "updated_at": "2026-12-06T00:00:00.000Z"
        }]
    })
}

fn document_text() -> String {
    serde_json::to_string_pretty(&backup_document()).expect("the fixture must encode")
}

/// Every observable local row and counter a failed restore must leave alone.
fn snapshot(store: &LocalStore) -> Value {
    json!({
        "accounts": store.list_active(Entity::Account).expect("accounts"),
        "categories": store.list_active(Entity::Category).expect("categories"),
        "transactions": store.list_active(Entity::Transaction).expect("transactions"),
        "subscriptions": store.list_active(Entity::Subscription).expect("subscriptions"),
        "budgets": store.list_active(Entity::Budget).expect("budgets"),
        "goals": store.list_active(Entity::Goal).expect("goals"),
        "fx_rates": store.list_active(fx_rate_entity()).expect("fx_rates"),
        "pending": store.pending_count().expect("pending"),
        "conflicts": store.conflict_count().expect("conflicts"),
        "last_seq": store.last_seq().expect("cursor"),
        "bootstrap_done": store.bootstrap_done().expect("bootstrap marker"),
        "profile": format!("{:?}", store.profile().expect("profile")),
    })
}

fn rejected(store: &mut LocalStore, contents: &str) -> String {
    let error = store
        .restore_backup(contents)
        .expect_err("the document must be rejected");
    match error {
        StoreError::InvalidBackup(message) => message,
        other => panic!("expected an invalid backup, got {other:?}"),
    }
}

fn invalid(mutate: impl FnOnce(&mut Value)) -> String {
    let mut document = backup_document();
    mutate(&mut document);
    serde_json::to_string(&document).expect("the fixture must encode")
}

#[test]
fn a_local_profile_exports_a_versioned_backup_document() {
    let dir = TempDir::new("backup-export");
    let mut store = local_store(&dir, "EUR");
    backup_ledger(&mut store);
    let profile = store.profile().expect("profile").expect("profile");

    let export = store
        .export_backup("0.1.3")
        .expect("the export must succeed");
    let document = export
        .document
        .as_object()
        .expect("the document is an object");

    assert_eq!(document["app"], json!("fin"));
    assert_eq!(document["kind"], json!("fin-local-backup"));
    assert_eq!(document["schema_version"], json!(1));
    assert_eq!(document["app_version"], json!("0.1.3"));
    assert_eq!(document["profile"]["profile_id"], json!(profile.profile_id));
    assert_eq!(document["profile"]["base_currency"], json!("EUR"));
    let exported_at = document["exported_at"]
        .as_str()
        .expect("exported_at is a string");
    assert!(
        exported_at.ends_with('Z') && exported_at.len() >= 20,
        "exported_at must be an ISO-8601 UTC timestamp, got {exported_at}"
    );
    assert_eq!(
        export.file_name,
        format!("fin-backup-{}.json", &exported_at[..10])
    );
    assert!(document.get("user").is_none(), "a local backup has no user");
    assert!(document.get("deleted_at").is_none());

    // The seeded starter ledger plus the rows the fixture writes.
    for (key, entity) in [
        ("accounts", Entity::Account),
        ("categories", Entity::Category),
        ("transactions", Entity::Transaction),
        ("subscriptions", Entity::Subscription),
        ("budgets", Entity::Budget),
        ("goals", Entity::Goal),
        ("fx_rates", fx_rate_entity()),
    ] {
        let rows = document[key].as_array().expect("an entity array");
        assert_eq!(
            rows.len(),
            store.count_active(entity).expect("rows") as usize,
            "{key} exports every active row"
        );
        assert!(
            rows.iter().all(|row| row.get("deleted_at").is_none()),
            "{key} carries no tombstones"
        );
    }

    let account = document["accounts"]
        .as_array()
        .expect("accounts")
        .iter()
        .find(|row| row["id"] == json!(ACCOUNT_ID))
        .expect("the fixture account is exported");
    assert_eq!(account["version"], json!(1));
    assert_eq!(account["institution"], json!("Bank"));

    let budget = document["budgets"]
        .as_array()
        .expect("budgets")
        .iter()
        .find(|row| row["id"] == json!(BUDGET_ID))
        .expect("the fixture budget is exported");
    assert_eq!(budget["rollover"], json!(true));

    let subscription = document["subscriptions"]
        .as_array()
        .expect("subscriptions")
        .iter()
        .find(|row| row["id"] == json!(SUBSCRIPTION_ID))
        .expect("the fixture subscription is exported");
    assert_eq!(
        subscription["direction"],
        json!("expense"),
        "a subscription written without direction exports the default"
    );

    let child = document["categories"]
        .as_array()
        .expect("categories")
        .iter()
        .find(|row| row["id"] == json!(CHILD_CATEGORY_ID))
        .expect("the fixture child category is exported");
    assert_eq!(child["parent_id"], json!(CATEGORY_ID));
    assert_eq!(child["version"], json!(1));
}

#[test]
fn the_export_normalizes_version_and_orders_each_array_by_created_at_then_id() {
    let dir = TempDir::new("backup-normalize");
    let mut store = local_store(&dir, "EUR");
    backup_ledger(&mut store);
    drop(store);

    // The child was inserted after its parent; editing its timestamp to be
    // older must be enough to put it first in the export, which proves the
    // order is (created_at, id) and not the insertion order.
    {
        let conn = inspect_connection(&dir.db());
        conn.execute(
            "UPDATE categories SET created_at = '2026-11-01T00:00:00.000Z'
             WHERE id = ?1",
            [CHILD_CATEGORY_ID],
        )
        .expect("the fixture must write");
        conn.execute("UPDATE goals SET version = 3 WHERE id = ?1", [GOAL_ID])
            .expect("the fixture must write");
    }

    let store = LocalStore::open(dir.db()).expect("reopen");
    let export = store
        .export_backup("0.1.3")
        .expect("the export must succeed");
    let categories = export.document["categories"]
        .as_array()
        .expect("categories");
    let position = |id: &str| {
        categories
            .iter()
            .position(|row| row["id"] == json!(id))
            .unwrap_or_else(|| panic!("{id} must be exported"))
    };
    assert!(
        position(CHILD_CATEGORY_ID) < position(CATEGORY_ID),
        "the array is ordered by created_at, not by insertion order"
    );
    let goal = export.document["goals"]
        .as_array()
        .expect("goals")
        .iter()
        .find(|row| row["id"] == json!(GOAL_ID))
        .expect("the fixture goal is exported");
    assert_eq!(
        goal["version"],
        json!(3),
        "a row version above one is exported as it is"
    );
}

#[test]
fn a_backup_row_version_is_required_and_zero_normalizes_to_one() {
    let dir = TempDir::new("backup-version-contract");
    let mut store = local_store(&dir, "EUR");
    let before = snapshot(&store);

    let message = rejected(
        &mut store,
        &invalid(|document| {
            document["goals"][0]
                .as_object_mut()
                .expect("goal object")
                .remove("version");
        }),
    );
    assert!(
        message.contains("goals[0].version") && message.contains("is missing"),
        "a missing version names its path and is missing, got {message}"
    );

    let message = rejected(
        &mut store,
        &invalid(|document| {
            document["fx_rates"][0]["version"] = json!(-3);
        }),
    );
    assert!(
        message.contains("fx_rates[0].version") && message.contains("must not be negative"),
        "a negative version names its path and the constraint, got {message}"
    );
    assert_eq!(snapshot(&store), before, "rejected versions write nothing");

    let mut document = backup_document();
    for key in [
        "accounts",
        "categories",
        "transactions",
        "subscriptions",
        "budgets",
        "goals",
        "fx_rates",
    ] {
        document[key][0]["version"] = json!(0);
    }
    let contents = serde_json::to_string(&document).expect("encode");
    let preview = store
        .preview_backup(&contents)
        .expect("version 0 is accepted as portable version 1");
    assert_eq!(preview.counts.total(), 8);
    let report = store
        .restore_backup(&contents)
        .expect("version 0 restores as version 1");
    assert_eq!(report.counts, preview.counts);
    for (key, entity) in [
        ("accounts", Entity::Account),
        ("categories", Entity::Category),
        ("transactions", Entity::Transaction),
        ("subscriptions", Entity::Subscription),
        ("budgets", Entity::Budget),
        ("goals", Entity::Goal),
        ("fx_rates", fx_rate_entity()),
    ] {
        for row in store.list_active(entity).expect("rows") {
            assert_eq!(row["version"], json!(1), "{key} restores at version 1");
        }
    }
}

#[test]
fn export_reads_every_entity_inside_one_read_transaction() {
    let dir = TempDir::new("backup-export-transaction");
    let mut store = local_store(&dir, "EUR");
    backup_ledger(&mut store);

    store
        .connection()
        .execute_batch("BEGIN")
        .expect("the fixture must open an outer transaction");
    let error = store
        .export_backup("0.1.3")
        .expect_err("export must begin its own single read transaction");
    assert!(
        matches!(error, StoreError::Sqlite(_)),
        "unexpected error: {error:?}"
    );
    store
        .connection()
        .execute_batch("ROLLBACK")
        .expect("the fixture must close its outer transaction");

    let export = store
        .export_backup("0.1.3")
        .expect("export works once the connection is autocommit again");
    assert_eq!(export.document["kind"], json!("fin-local-backup"));
}

#[test]
fn a_backup_exports_and_restores_every_page_above_the_list_limit() {
    let dir = TempDir::new("backup-multipage");
    let mut store = local_store(&dir, "EUR");
    let account_id = store
        .list_active(Entity::Account)
        .expect("accounts")
        .first()
        .and_then(|row| row["id"].as_str().map(str::to_string))
        .expect("the seeded account");
    let total = LIST_LIMIT as usize + 1;
    assert_eq!(total, 501, "the fixture must cross the page boundary");
    {
        let transaction = store
            .connection_mut()
            .transaction()
            .expect("the fixture must open one transaction");
        for index in 1..=total {
            let id = format!("0194f0a0-0000-7000-8000-{index:012}");
            transaction
                .execute(
                    "INSERT INTO transactions
                     (id, account_id, date, amount_minor, currency, description,
                      source, version, created_at, updated_at)
                     VALUES (
                         ?1, ?2, '2026-12-02', -1, 'EUR', ?3, 'desktop', 1,
                         strftime('%Y-%m-%dT%H:%M:%fZ', '2026-12-01 00:00:00',
                                  printf('+%d seconds', ?4)),
                         strftime('%Y-%m-%dT%H:%M:%fZ', '2026-12-01 00:00:00',
                                  printf('+%d seconds', ?4))
                     )",
                    rusqlite::params![
                        id,
                        account_id,
                        format!("row {index}"),
                        100_000_i64 - index as i64
                    ],
                )
                .expect("the fixture transaction row must insert");
        }
        transaction.commit().expect("the fixture must commit");
    }

    let source_store = store;
    let expected_ids: Vec<String> = (1..=total)
        .rev()
        .map(|index| format!("0194f0a0-0000-7000-8000-{index:012}"))
        .collect();
    let source_total: usize = Entity::ALL
        .iter()
        .map(|entity| source_store.count_active(*entity).expect("rows") as usize)
        .sum();
    assert_eq!(
        source_total,
        total + 8,
        "the seed rows plus the 501 transactions are active"
    );

    let export = source_store
        .export_backup("0.1.3")
        .expect("the multi-page export must succeed");
    let exported = export.document["transactions"]
        .as_array()
        .expect("transactions array");
    assert_eq!(
        exported.len(),
        total,
        "every transaction across both pages is exported"
    );
    let exported_ids: Vec<String> = exported
        .iter()
        .map(|row| row["id"].as_str().expect("id").to_string())
        .collect();
    assert_eq!(
        exported_ids, expected_ids,
        "the export keeps the global (created_at, id) order"
    );
    assert_eq!(exported[0]["description"], json!("row 501"));
    assert_eq!(exported[total - 1]["description"], json!("row 1"));

    let contents = serde_json::to_string(&export.document).expect("the document must encode");
    let target = TempDir::new("backup-multipage-target");
    let mut target_store = local_store(&target, "EUR");
    let preview = target_store
        .preview_backup(&contents)
        .expect("the preview must accept the multi-page backup");
    assert_eq!(preview.counts.transactions, total);
    assert_eq!(preview.counts.total(), source_total);

    let report = target_store
        .restore_backup(&contents)
        .expect("the multi-page restore must succeed");
    assert_eq!(report.counts, preview.counts);
    assert_eq!(report.counts.transactions, total);
    assert_eq!(
        report.counts.total(),
        source_total,
        "every exported row restores exactly once"
    );
    let restored = target_store
        .list_active_page(Entity::Transaction, 0, total as u32 + 1)
        .expect("restored transactions");
    assert_eq!(restored.len(), total);
    let restored_ids: Vec<String> = restored
        .iter()
        .map(|row| row["id"].as_str().expect("id").to_string())
        .collect();
    assert_eq!(
        restored_ids, expected_ids,
        "restore keeps all rows in order"
    );
    let source_rows = source_store
        .list_active_page(Entity::Transaction, 0, total as u32 + 1)
        .expect("source transactions");
    assert_eq!(
        restored, source_rows,
        "the restored rows match the source rows"
    );
    assert_eq!(
        target_store.pending_count().expect("pending"),
        source_total as i64,
        "one create is queued per restored row"
    );
    assert_eq!(
        target_store
            .count_active(Entity::Transaction)
            .expect("transactions"),
        total as i64
    );
}

#[test]
fn a_backup_round_trips_into_another_local_profile() {
    let source = TempDir::new("backup-round-trip-source");
    let mut source_store = local_store(&source, "USD");
    backup_ledger(&mut source_store);
    let export = source_store
        .export_backup("0.1.3")
        .expect("the export must succeed");
    let contents = serde_json::to_string(&export.document).expect("the document must encode");

    let target = TempDir::new("backup-round-trip-target");
    let mut target_store = local_store(&target, "EUR");
    let target_profile = target_store.profile().expect("profile").expect("profile");

    let preview = target_store
        .preview_backup(&contents)
        .expect("the preview must accept the export");
    assert_eq!(preview.base_currency, "USD");
    assert_eq!(
        preview.exported_at,
        export.document["exported_at"]
            .as_str()
            .expect("the export carries exported_at")
    );
    assert_eq!(preview.app_version, "0.1.3");
    for (count, entity) in [
        (preview.counts.accounts, Entity::Account),
        (preview.counts.categories, Entity::Category),
        (preview.counts.transactions, Entity::Transaction),
        (preview.counts.subscriptions, Entity::Subscription),
        (preview.counts.budgets, Entity::Budget),
        (preview.counts.goals, Entity::Goal),
    ] {
        assert_eq!(
            count,
            source_store.count_active(entity).expect("rows") as usize,
            "the preview counts the exported {} rows",
            entity.as_str()
        );
    }
    let source_rows: usize = Entity::ALL
        .iter()
        .map(|entity| source_store.count_active(*entity).expect("rows") as usize)
        .sum();
    assert_eq!(
        preview.counts.total(),
        source_rows,
        "the preview total counts fx_rates too"
    );

    let report = target_store
        .restore_backup(&contents)
        .expect("the restore must succeed");
    assert_eq!(report.counts, preview.counts);
    assert_eq!(report.profile.mode, ProfileMode::Local);
    assert_eq!(
        report.profile.profile_id, target_profile.profile_id,
        "the device keeps its own identity"
    );
    assert_eq!(
        report.profile.base_currency, "USD",
        "the backup base currency is adopted"
    );

    for entity in Entity::ALL {
        assert_eq!(
            target_store.list_active(entity).expect("rows"),
            source_store.list_active(entity).expect("rows"),
            "a restored {} row must equal the exported one",
            entity.as_str()
        );
    }
    let restored_rows: i64 = Entity::ALL
        .iter()
        .map(|entity| target_store.count_active(*entity).expect("rows"))
        .sum();
    assert_eq!(
        target_store.pending_count().expect("pending"),
        restored_rows,
        "one create is queued per restored row"
    );
    for pending in target_store.pending_mutations(100).expect("pending") {
        assert_eq!(pending.op, MutationOp::Create);
        assert_eq!(pending.base_version, 0, "a restored row is a new create");
    }
    assert_eq!(target_store.last_seq().expect("cursor"), 0);
    assert!(!target_store.bootstrap_done().expect("bootstrap marker"));
    assert_eq!(target_store.conflict_count().expect("conflicts"), 0);
}

#[test]
fn a_restore_replaces_the_ledger_and_resets_the_sync_state() {
    let dir = TempDir::new("backup-restore-reset");
    let mut store = local_store(&dir, "EUR");
    assert_eq!(
        store.pending_count().expect("pending"),
        8,
        "the seed queues one create per row"
    );

    // Advance the cursor and turn one queued seed create into a conflict, so
    // the restore has something to clear.
    store.apply_batch(&[], 7).expect("the cursor must move");
    let queued = store.pending_mutations(1).expect("pending");
    let conflict = queued.first().expect("the seed queued a create");
    store
        .apply_push_result(
            &[],
            &[crate::PushConflict {
                mutation_id: conflict.mutation_id.clone(),
                server_version: Some(2),
                server_payload: None,
                reason: "version_mismatch".to_string(),
            }],
        )
        .expect("the conflict must be recorded");
    assert_eq!(store.conflict_count().expect("conflicts"), 1);
    assert_eq!(store.last_seq().expect("cursor"), 7);
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);

    let report = store
        .restore_backup(&document_text())
        .expect("the restore must succeed");

    assert_eq!(report.counts.accounts, 1);
    assert_eq!(report.counts.categories, 2);
    assert_eq!(store.count_active(Entity::Category).expect("categories"), 2);
    assert_eq!(
        store.pending_count().expect("pending"),
        8,
        "the seed outbox is cleared before the restored rows are queued"
    );
    assert_eq!(store.conflict_count().expect("conflicts"), 0);
    assert_eq!(store.last_seq().expect("cursor"), 0);
}

#[test]
fn a_rejected_document_leaves_the_ledger_outbox_cursor_and_profile_untouched() {
    let dir = TempDir::new("backup-atomic");
    let mut store = local_store(&dir, "EUR");
    store.apply_batch(&[], 5).expect("the cursor must move");
    let before = snapshot(&store);

    let error = store
        .restore_backup(&invalid(|document| {
            document["transactions"][0]["account_id"] =
                json!("0194f0a0-0000-7000-8000-0000000000ff");
        }))
        .expect_err("an orphan transaction must be rejected");
    assert!(
        matches!(error, StoreError::InvalidBackup(_)),
        "unexpected error: {error:?}"
    );

    assert_eq!(
        snapshot(&store),
        before,
        "a rejected restore must not touch a single local row or counter"
    );
}

#[test]
fn a_server_profile_has_no_local_backup() {
    let dir = TempDir::new("backup-server");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .replace_from_bootstrap(&crate::BootstrapSnapshot {
            accounts: vec![account_payload("Server checking")],
            last_seq: 4,
            ..crate::BootstrapSnapshot::default()
        })
        .expect("bootstrap");
    let before = snapshot(&store);

    for error in [
        store.export_backup("0.1.3").expect_err("export must fail"),
        store
            .preview_backup(&document_text())
            .expect_err("preview must fail"),
        store
            .restore_backup(&document_text())
            .expect_err("restore must fail"),
    ] {
        assert!(
            matches!(error, StoreError::NotLocalProfile),
            "unexpected error: {error:?}"
        );
        assert_eq!(error.to_string(), NOT_LOCAL_PROFILE_MESSAGE);
        assert!(
            error.to_string().contains("server export"),
            "the message must point at the server export"
        );
    }

    assert_eq!(snapshot(&store), before, "the server ledger stays as it is");
}

#[test]
fn a_server_profile_checks_its_mode_before_parsing_a_malformed_backup() {
    let dir = TempDir::new("backup-server-malformed");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .replace_from_bootstrap(&crate::BootstrapSnapshot {
            accounts: vec![account_payload("Server checking")],
            last_seq: 4,
            ..crate::BootstrapSnapshot::default()
        })
        .expect("bootstrap");
    let before = snapshot(&store);

    for contents in ["not json", "", "{\"app\": \"fin\""] {
        let error = store
            .preview_backup(contents)
            .expect_err("preview must refuse a server profile before parsing");
        assert!(
            matches!(error, StoreError::NotLocalProfile),
            "unexpected preview error: {error:?}"
        );
        let error = store
            .restore_backup(contents)
            .expect_err("restore must refuse a server profile before parsing");
        assert!(
            matches!(error, StoreError::NotLocalProfile),
            "unexpected restore error: {error:?}"
        );
    }
    assert_eq!(
        snapshot(&store),
        before,
        "a mode refusal leaves the server ledger untouched"
    );
}

#[test]
fn the_envelope_is_validated_before_anything_else() {
    let dir = TempDir::new("backup-envelope");
    let mut store = local_store(&dir, "EUR");
    let before = snapshot(&store);

    assert!(rejected(&mut store, "not json").contains("JSON"));

    let oversized = " ".repeat(MAX_BACKUP_BYTES + 1);
    let message = rejected(&mut store, &oversized);
    assert!(
        message.contains("10 MiB"),
        "the size cap must be named, got {message}"
    );

    assert!(rejected(
        &mut store,
        &invalid(|document| {
            document["app"] = json!("other");
        })
    )
    .contains("app"));
    assert!(rejected(
        &mut store,
        &invalid(|document| {
            document["kind"] = json!("data-export");
        })
    )
    .contains("kind"));
    assert!(rejected(
        &mut store,
        &invalid(|document| {
            document["schema_version"] = json!(2);
        })
    )
    .contains("schema_version"));

    let server_export = invalid(|document| {
        document.as_object_mut().expect("object").remove("profile");
        document["user"] = json!({ "id": PROFILE_ID, "email": "user@example.com" });
    });
    let message = rejected(&mut store, &server_export);
    assert!(
        message.contains("server export"),
        "a DataExport must be named, got {message}"
    );

    assert!(rejected(
        &mut store,
        &invalid(|document| {
            document["profile"]["base_currency"] = json!("eur");
        })
    )
    .contains("profile.base_currency"));
    assert!(rejected(
        &mut store,
        &invalid(|document| {
            document["profile"]["profile_id"] = json!("not-a-uuid");
        })
    )
    .contains("profile.profile_id"));

    assert_eq!(
        snapshot(&store),
        before,
        "no rejected envelope may write to the ledger"
    );
}

#[test]
fn every_row_is_validated_with_its_path() {
    let dir = TempDir::new("backup-rows");
    let mut store = local_store(&dir, "EUR");

    let cases: Vec<(String, &str)> = vec![
        (
            invalid(|document| {
                document["accounts"][0]["id"] = json!("0194F0A0-0000-7000-8000-000000000001");
            }),
            "accounts[0].id",
        ),
        (
            invalid(|document| {
                document["categories"][1]["id"] = json!(ACCOUNT_ID);
            }),
            "categories[1].id",
        ),
        (
            invalid(|document| {
                document["accounts"][0]["currency"] = json!("usd");
            }),
            "accounts[0].currency",
        ),
        (
            invalid(|document| {
                document["accounts"][0]["type"] = json!("wallet");
            }),
            "accounts[0].type",
        ),
        (
            invalid(|document| {
                document["accounts"][0]["name"] = Value::Null;
            }),
            "accounts[0].name",
        ),
        (
            invalid(|document| {
                document["transactions"][0]["date"] = json!("2026-02-30");
            }),
            "transactions[0].date",
        ),
        (
            invalid(|document| {
                document["subscriptions"][0]["next_renewal"] = json!("2026-13-01");
            }),
            "subscriptions[0].next_renewal",
        ),
        (
            invalid(|document| {
                document["goals"][0]["target_date"] = json!("01/06/2027");
            }),
            "goals[0].target_date",
        ),
        (
            invalid(|document| {
                document["accounts"][0]["created_at"] = json!("2026-12-01 00:00:00");
            }),
            "accounts[0].created_at",
        ),
        (
            invalid(|document| {
                document["categories"][0]["kind"] = json!("saving");
            }),
            "categories[0].kind",
        ),
        (
            invalid(|document| {
                document["subscriptions"][0]["cadence"] = json!("daily");
            }),
            "subscriptions[0].cadence",
        ),
        (
            invalid(|document| {
                document["subscriptions"][0]["status"] = json!("paused");
            }),
            "subscriptions[0].status",
        ),
        (
            invalid(|document| {
                document["subscriptions"][0]["direction"] = json!("transfer");
            }),
            "subscriptions[0].direction",
        ),
        (
            invalid(|document| {
                document["budgets"][0]["period"] = json!("fortnight");
            }),
            "budgets[0].period",
        ),
        (
            invalid(|document| {
                document["subscriptions"][0]["confidence"] = json!(120);
            }),
            "subscriptions[0].confidence",
        ),
        (
            invalid(|document| {
                document["transactions"][0]["amount_minor"] = json!(0);
            }),
            "transactions[0].amount_minor",
        ),
        (
            invalid(|document| {
                document["budgets"][0]["amount_minor"] = json!(0);
            }),
            "budgets[0].amount_minor",
        ),
        (
            invalid(|document| {
                document["subscriptions"][0]["amount_minor"] = json!(-5);
            }),
            "subscriptions[0].amount_minor",
        ),
        (
            invalid(|document| {
                document["goals"][0]["target_minor"] = json!(0);
            }),
            "goals[0].target_minor",
        ),
        (
            invalid(|document| {
                document["accounts"][0]["deleted_at"] = json!("2026-12-10T00:00:00.000Z");
            }),
            "accounts[0].deleted_at",
        ),
        (
            invalid(|document| {
                document["budgets"][0]["rollover"] = json!("sometimes");
            }),
            "budgets[0].rollover",
        ),
        (
            invalid(|document| {
                document["accounts"][0]["name"] = json!("   ");
            }),
            "accounts[0].name",
        ),
        (
            invalid(|document| {
                document["categories"][0]["name"] = json!("");
            }),
            "categories[0].name",
        ),
        (
            invalid(|document| {
                document["subscriptions"][0]["merchant"] = json!(" \t ");
            }),
            "subscriptions[0].merchant",
        ),
        (
            invalid(|document| {
                document["goals"][0]["name"] = json!("");
            }),
            "goals[0].name",
        ),
        (
            invalid(|document| {
                document["accounts"][0]
                    .as_object_mut()
                    .expect("account object")
                    .remove("version");
            }),
            "accounts[0].version",
        ),
        (
            invalid(|document| {
                document["transactions"][0]["version"] = json!(-1);
            }),
            "transactions[0].version",
        ),
        (
            invalid(|document| {
                document["categories"][0]["version"] = json!("1");
            }),
            "categories[0].version",
        ),
        (
            invalid(|document| {
                document["budgets"][0]["version"] = json!(1.5);
            }),
            "budgets[0].version",
        ),
        (
            invalid(|document| {
                document["subscriptions"][0]["version"] = Value::Null;
            }),
            "subscriptions[0].version",
        ),
    ];

    for (contents, path) in cases {
        let message = rejected(&mut store, &contents);
        assert!(
            message.contains(path),
            "the error must name {path}, got {message}"
        );
    }
}

#[test]
fn dangling_references_and_category_cycles_are_rejected() {
    let dir = TempDir::new("backup-references");
    let mut store = local_store(&dir, "EUR");
    let before = snapshot(&store);

    let cases: Vec<(String, &str)> = vec![
        (
            invalid(|document| {
                document["transactions"][0]["category_id"] =
                    json!("0194f0a0-0000-7000-8000-0000000000ff");
            }),
            "transactions[0].category_id",
        ),
        (
            invalid(|document| {
                document["budgets"][0]["category_id"] =
                    json!("0194f0a0-0000-7000-8000-0000000000ff");
            }),
            "budgets[0].category_id",
        ),
        (
            invalid(|document| {
                document["goals"][0]["account_id"] = json!("0194f0a0-0000-7000-8000-0000000000ff");
            }),
            "goals[0].account_id",
        ),
        (
            invalid(|document| {
                document["categories"][1]["parent_id"] =
                    json!("0194f0a0-0000-7000-8000-0000000000ff");
            }),
            "categories[1].parent_id",
        ),
        (
            invalid(|document| {
                document["categories"][0]["parent_id"] = json!(CHILD_CATEGORY_ID);
            }),
            "categories[0].parent_id",
        ),
    ];

    for (contents, path) in cases {
        let message = rejected(&mut store, &contents);
        assert!(
            message.contains(path),
            "the error must name {path}, got {message}"
        );
    }

    assert_eq!(snapshot(&store), before);
}

#[test]
fn a_restored_row_is_editable_and_coalesces_into_its_queued_create() {
    let dir = TempDir::new("backup-after-restore");
    let mut store = local_store(&dir, "EUR");
    store
        .restore_backup(&document_text())
        .expect("the restore must succeed");

    let write = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Update,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({ "name": "Everyday renamed" }),
        })
        .expect("a restored row must be writable");
    assert_eq!(
        write.version, 1,
        "a restored row is a pending create, so an edit keeps version 1"
    );

    let pending = store
        .pending_for_entity(Entity::Account, ACCOUNT_ID)
        .expect("pending")
        .expect("the create is still queued");
    assert_eq!(pending.op, MutationOp::Create);
    assert_eq!(pending.base_version, 0);
    assert_eq!(pending.payload["name"], json!("Everyday renamed"));

    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("row")
        .expect("the row exists");
    assert_eq!(row["name"], json!("Everyday renamed"));
    assert_eq!(row["created_at"], json!("2026-12-01T00:00:00.000Z"));
    let restored_rows: i64 = Entity::ALL
        .iter()
        .map(|entity| store.count_active(*entity).expect("rows"))
        .sum();
    assert_eq!(
        store.pending_count().expect("pending"),
        restored_rows,
        "an edit coalesces into the queued create instead of adding a mutation"
    );
}

#[test]
fn the_preview_validates_without_writing() {
    let dir = TempDir::new("backup-preview");
    let store = local_store(&dir, "EUR");
    let before = snapshot(&store);

    let preview = store
        .preview_backup(&document_text())
        .expect("the preview must accept a valid document");
    assert_eq!(preview.base_currency, "USD");
    assert_eq!(preview.counts.categories, 2);
    assert_eq!(snapshot(&store), before);

    let error = store
        .preview_backup(&invalid(|document| {
            document["schema_version"] = json!(1.5);
        }))
        .expect_err("a fractional schema version must be rejected");
    assert!(matches!(error, StoreError::InvalidBackup(_)));

    let error = store
        .preview_backup("")
        .expect_err("an empty document must be rejected");
    assert!(matches!(error, StoreError::InvalidBackup(_)));

    assert_eq!(snapshot(&store), before);
}

#[test]
fn a_restored_account_create_payload_matches_the_server_account_create() {
    let dir = TempDir::new("backup-account-payload");
    let mut store = local_store(&dir, "EUR");
    store
        .restore_backup(&document_text())
        .expect("the restore must succeed");

    let pending = store.pending_mutations(100).expect("pending");
    let account = pending
        .iter()
        .find(|mutation| mutation.entity == Entity::Account)
        .expect("the account create must be queued");
    assert_eq!(account.op, MutationOp::Create);
    assert_eq!(account.base_version, 0);
    let mut keys: Vec<&str> = account
        .payload
        .as_object()
        .expect("the create payload is an object")
        .keys()
        .map(String::as_str)
        .collect();
    keys.sort_unstable();
    assert_eq!(
        keys,
        vec![
            "currency",
            "institution",
            "name",
            "opening_balance_minor",
            "type",
        ],
        "the account create payload must match AccountCreate"
    );
    assert!(!account
        .payload
        .as_object()
        .expect("the create payload is an object")
        .contains_key("archived_at"));
    assert!(!account
        .payload
        .as_object()
        .expect("the create payload is an object")
        .contains_key("archived"));

    let mut archived = backup_document();
    archived["accounts"][0]["archived_at"] = json!("2026-12-03T00:00:00.000Z");
    let dir = TempDir::new("backup-account-archived");
    let mut store = local_store(&dir, "EUR");
    store
        .restore_backup(&serde_json::to_string(&archived).expect("serialize"))
        .expect("the archived restore must succeed");
    let pending = store.pending_mutations(100).expect("pending");
    let account = pending
        .iter()
        .find(|mutation| mutation.entity == Entity::Account)
        .expect("the account create must be queued");
    let mut keys: Vec<&str> = account
        .payload
        .as_object()
        .expect("the create payload is an object")
        .keys()
        .map(String::as_str)
        .collect();
    keys.sort_unstable();
    assert_eq!(
        keys,
        vec![
            "archived",
            "currency",
            "institution",
            "name",
            "opening_balance_minor",
            "type",
        ],
        "a restored archived account create payload must match AccountCreate"
    );
    assert_eq!(
        account.payload["archived"],
        json!(true),
        "a restored archived account must upload archived"
    );
    assert!(!account
        .payload
        .as_object()
        .expect("the create payload is an object")
        .contains_key("archived_at"));
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("row")
        .expect("the restored account exists");
    assert_eq!(
        row["archived_at"],
        json!("2026-12-03T00:00:00.000Z"),
        "the archive timestamp stays in the local mirror"
    );
}

#[test]
fn backup_roundtrip_preserves_subscription_direction_and_defaults_legacy_rows() {
    let source = TempDir::new("backup-subscription-direction-source");
    let mut source_store = local_store(&source, "EUR");
    source_store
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
        .expect("the income subscription must write");
    let export = source_store
        .export_backup("0.1.3")
        .expect("the export must succeed");
    let exported = export.document["subscriptions"]
        .as_array()
        .expect("subscriptions")
        .iter()
        .find(|row| row["id"] == json!(SUBSCRIPTION_ID))
        .expect("the income subscription is exported");
    assert_eq!(exported["direction"], json!("income"));
    let contents = serde_json::to_string(&export.document).expect("the document must encode");

    let target = TempDir::new("backup-subscription-direction-target");
    let mut target_store = local_store(&target, "EUR");
    let report = target_store
        .restore_backup(&contents)
        .expect("the restore must succeed");
    assert_eq!(report.counts.subscriptions, 1);
    let restored = target_store
        .entity_json(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("read")
        .expect("the restored subscription");
    assert_eq!(restored["direction"], json!("income"));
    assert_eq!(restored["currency"], json!("USDC"));
    let pending = target_store
        .pending_for_entity(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("pending lookup")
        .expect("the restored create is queued");
    assert_eq!(pending.payload["direction"], json!("income"));

    let mut legacy = backup_document();
    legacy["subscriptions"][0]
        .as_object_mut()
        .expect("subscription object")
        .remove("direction");
    let legacy_text = serde_json::to_string(&legacy).expect("the fixture must encode");
    let legacy_dir = TempDir::new("backup-subscription-direction-legacy");
    let mut legacy_store = local_store(&legacy_dir, "EUR");
    let preview = legacy_store
        .preview_backup(&legacy_text)
        .expect("a backup without direction must be accepted");
    assert_eq!(preview.counts.subscriptions, 1);
    legacy_store
        .restore_backup(&legacy_text)
        .expect("a backup without direction must restore");
    let row = legacy_store
        .entity_json(Entity::Subscription, SUBSCRIPTION_ID)
        .expect("read")
        .expect("the restored legacy subscription");
    assert_eq!(
        row["direction"],
        json!("expense"),
        "a backup row without direction defaults to expense"
    );
}

// --- encrypted v2 backup envelope (S1) -----------------------------------

const PORTABLE_SALT: [u8; 16] = [
    0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x0e, 0x0f,
];
const PORTABLE_NONCE: [u8; 12] = [
    0x10, 0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x1b,
];
const PORTABLE_CIPHERTEXT: &str = "ZHcRqX/fzh6lmvupr5gBimpJNx6GNd4qV+Zb/KkExEI=";
const PORTABLE_ENVELOPE: &str = "{\"kind\":\"fin-local-backup\",\"schema_version\":2,\"encryption\":{\"alg\":\"AES-256-GCM\",\"kdf\":\"PBKDF2-HMAC-SHA256\",\"iterations\":600000,\"salt\":\"AAECAwQFBgcICQoLDA0ODw==\",\"nonce\":\"EBESExQVFhcYGRob\"},\"ciphertext\":\"ZHcRqX/fzh6lmvupr5gBimpJNx6GNd4qV+Zb/KkExEI=\"}";
const PORTABLE_PASSPHRASE: &str = "correct horse battery staple";

fn encrypted_contents() -> String {
    let dir = TempDir::new("backup-encrypted-fixture");
    let mut store = local_store(&dir, "EUR");
    backup_ledger(&mut store);
    let export = store
        .export_backup_with_passphrase("0.1.3", Some("s3cret-passphrase"))
        .expect("the encrypted export must succeed");
    serde_json::to_string(&export.document).expect("the envelope must encode")
}

fn decode_base64(value: &str) -> Vec<u8> {
    use base64::Engine as _;
    base64::engine::general_purpose::STANDARD
        .decode(value)
        .expect("the fixture must be standard base64")
}

fn encode_base64(bytes: &[u8]) -> String {
    use base64::Engine as _;
    base64::engine::general_purpose::STANDARD.encode(bytes)
}

fn rejected_encrypted(contents: &str, passphrase: Option<&str>) -> String {
    let dir = TempDir::new("backup-encrypted-rejection");
    let store = local_store(&dir, "EUR");
    let before = snapshot(&store);
    let error = store
        .preview_backup_with_passphrase(contents, passphrase)
        .expect_err("the encrypted backup must be rejected");
    assert_eq!(snapshot(&store), before);
    match error {
        StoreError::InvalidBackup(message) => message,
        other => panic!("expected an invalid backup, got {other:?}"),
    }
}

fn encrypted_with(mutate: impl FnOnce(&mut Value)) -> String {
    let mut document: Value =
        serde_json::from_str(&encrypted_contents()).expect("the fixture is a document");
    mutate(&mut document);
    serde_json::to_string(&document).expect("the mutated envelope must encode")
}

#[test]
fn a_fixed_salt_and_nonce_match_the_android_portable_vector() {
    let envelope = encrypt_backup_envelope(
        b"hello fin backup",
        PORTABLE_PASSPHRASE,
        &PORTABLE_SALT,
        &PORTABLE_NONCE,
    )
    .expect("the envelope must encrypt");

    assert_eq!(envelope, PORTABLE_ENVELOPE);
    assert_eq!(crate::BACKUP_ENVELOPE_SCHEMA_VERSION, 2);
    assert_eq!(crate::BACKUP_ENCRYPTION_ALG, "AES-256-GCM");
    assert_eq!(crate::BACKUP_ENCRYPTION_KDF, "PBKDF2-HMAC-SHA256");
    assert_eq!(crate::BACKUP_ENCRYPTION_ITERATIONS, 600_000);
    assert_eq!(crate::BACKUP_ENCRYPTION_AAD, "fin-local-backup:v2");
}

#[test]
fn decrypt_reads_the_android_portable_vector_back() {
    let plaintext = decrypt_backup_envelope(
        &PORTABLE_SALT,
        &PORTABLE_NONCE,
        &decode_base64(PORTABLE_CIPHERTEXT),
        PORTABLE_PASSPHRASE,
    )
    .expect("the portable vector must decrypt");

    assert_eq!(plaintext, b"hello fin backup");
}

#[test]
fn a_non_ascii_passphrase_uses_utf8() {
    let plaintext = decrypt_backup_envelope(
        &PORTABLE_SALT,
        &PORTABLE_NONCE,
        &decode_base64("5WrV1gR8z9TC3uyDdEufqOZ+f0rpGTii8sRX4l/3O0M="),
        "caf\u{00e9} \u{1f512}",
    )
    .expect("the non-ASCII vector must decrypt");

    assert_eq!(plaintext, b"hello fin backup");
}

#[test]
fn an_encrypted_backup_round_trips_into_another_local_profile() {
    let source = TempDir::new("backup-encrypted-source");
    let mut source_store = local_store(&source, "USD");
    backup_ledger(&mut source_store);
    let export = source_store
        .export_backup_with_passphrase("0.1.3", Some("correct horse battery staple"))
        .expect("the encrypted export must succeed");
    let document = export
        .document
        .as_object()
        .expect("the envelope is an object");

    assert!(!document.contains_key("app"), "v2 has no inner v1 root");
    assert_eq!(document["kind"], json!("fin-local-backup"));
    assert_eq!(document["schema_version"], json!(2));
    assert_eq!(document["encryption"]["alg"], json!("AES-256-GCM"));
    assert_eq!(document["encryption"]["kdf"], json!("PBKDF2-HMAC-SHA256"));
    assert_eq!(document["encryption"]["iterations"], json!(600000));
    assert_eq!(
        decode_base64(document["encryption"]["salt"].as_str().unwrap()).len(),
        16
    );
    assert_eq!(
        decode_base64(document["encryption"]["nonce"].as_str().unwrap()).len(),
        12
    );
    assert!(!document["ciphertext"].as_str().unwrap().is_empty());
    let serialized = serde_json::to_string(&export.document).expect("serialize");
    assert!(
        !serialized.contains("Everyday") && !serialized.contains("Groceries"),
        "the encrypted backup must not carry plaintext rows: {serialized}"
    );
    assert!(
        export.file_name.starts_with("fin-backup-") && export.file_name.ends_with(".json"),
        "the encrypted backup keeps the dated file name: {}",
        export.file_name
    );

    let target = TempDir::new("backup-encrypted-target");
    let mut target_store = local_store(&target, "EUR");
    let preview = target_store
        .preview_backup_with_passphrase(&serialized, Some("correct horse battery staple"))
        .expect("the encrypted preview must succeed");
    assert!(preview.encrypted);
    assert_eq!(preview.base_currency, "USD");
    assert_eq!(
        preview.counts.categories,
        source_store
            .count_active(Entity::Category)
            .expect("categories") as usize
    );

    let report = target_store
        .restore_backup_with_passphrase(&serialized, Some("correct horse battery staple"))
        .expect("the encrypted restore must succeed");
    assert_eq!(report.counts, preview.counts);
    for entity in Entity::ALL {
        assert_eq!(
            target_store.list_active(entity).expect("rows"),
            source_store.list_active(entity).expect("rows"),
            "a restored encrypted {} row must equal the exported one",
            entity.as_str()
        );
    }
}

#[test]
fn a_wrong_or_missing_passphrase_is_typed_and_never_touches_the_ledger() {
    let dir = TempDir::new("backup-encrypted-wrong-passphrase");
    let mut store = local_store(&dir, "EUR");
    let contents = encrypted_contents();
    let before = snapshot(&store);

    let error = store
        .preview_backup_with_passphrase(&contents, Some("wrong"))
        .expect_err("a wrong passphrase must be rejected");
    assert!(matches!(error, StoreError::WrongPassphrase), "{error:?}");
    assert_eq!(error.to_string(), crate::WRONG_PASSPHRASE_MESSAGE);

    let error = store
        .restore_backup_with_passphrase(&contents, Some("wrong"))
        .expect_err("a wrong passphrase must not restore");
    assert!(matches!(error, StoreError::WrongPassphrase), "{error:?}");
    assert_eq!(error.to_string(), crate::WRONG_PASSPHRASE_MESSAGE);
    assert_eq!(snapshot(&store), before);

    for passphrase in [None, Some("")] {
        let error = store
            .preview_backup_with_passphrase(&contents, passphrase)
            .expect_err("an encrypted backup needs its passphrase");
        assert!(
            matches!(error, StoreError::InvalidBackup(_)),
            "unexpected error: {error:?}"
        );
        assert!(
            error.to_string().contains("passphrase") && error.to_string().contains("encrypted"),
            "the message must explain that the passphrase is required: {error}"
        );
        assert_eq!(
            error.to_string(),
            format!(
                "invalid backup: {}",
                crate::ENCRYPTED_BACKUP_NEEDS_PASSPHRASE_MESSAGE
            )
        );
    }
    assert_eq!(snapshot(&store), before);
}

#[test]
fn a_v1_plaintext_backup_ignores_an_unused_passphrase() {
    let dir = TempDir::new("backup-v1-with-passphrase");
    let mut store = local_store(&dir, "EUR");
    backup_ledger(&mut store);
    let export = store.export_backup("0.1.3").expect("plaintext export");
    let contents = serde_json::to_string(&export.document).expect("serialize");

    let preview = store
        .preview_backup_with_passphrase(&contents, Some("unused passphrase"))
        .expect("a v1 document ignores the passphrase");
    assert!(!preview.encrypted);
    assert_eq!(preview.app_version, "0.1.3");

    let report = store
        .restore_backup_with_passphrase(&contents, Some("unused passphrase"))
        .expect("a v1 restore ignores the passphrase");
    assert!(report.counts.accounts > 0);
}

#[test]
fn tampered_ciphertext_and_tampered_headers_are_rejected() {
    let dir = TempDir::new("backup-encrypted-tamper");
    let store = local_store(&dir, "EUR");
    let before = snapshot(&store);

    let mut ciphertext = decode_base64(PORTABLE_CIPHERTEXT);
    ciphertext[0] ^= 0x01;
    let envelope = encrypted_with(|document| {
        document["ciphertext"] = json!(encode_base64(&ciphertext));
    });
    let error = store
        .preview_backup_with_passphrase(&envelope, Some(PORTABLE_PASSPHRASE))
        .expect_err("tampered ciphertext must fail authentication");
    assert!(matches!(error, StoreError::WrongPassphrase), "{error:?}");
    assert_eq!(snapshot(&store), before);

    let cases: Vec<(String, &str)> = vec![
        (
            encrypted_with(|document| document["kind"] = json!("fin-backup")),
            "kind",
        ),
        (
            encrypted_with(|document| document["schema_version"] = json!(3)),
            "schema_version",
        ),
        (
            encrypted_with(|document| {
                document.as_object_mut().unwrap().remove("encryption");
            }),
            "schema_version",
        ),
        (
            encrypted_with(|document| document["encryption"] = Value::Null),
            "encryption",
        ),
        (
            encrypted_with(|document| document["encryption"]["alg"] = json!("AES-128-GCM")),
            "encryption.alg",
        ),
        (
            encrypted_with(|document| document["encryption"]["kdf"] = json!("scrypt")),
            "encryption.kdf",
        ),
        (
            encrypted_with(|document| document["encryption"]["iterations"] = json!(1)),
            "encryption.iterations",
        ),
        (
            encrypted_with(|document| document["encryption"]["salt"] = json!("@@@")),
            "encryption.salt",
        ),
        (
            encrypted_with(|document| {
                document["encryption"]["salt"] = json!(encode_base64(&[0u8; 15]))
            }),
            "encryption.salt",
        ),
        (
            encrypted_with(|document| {
                document["encryption"]["nonce"] = json!(encode_base64(&[0u8; 16]))
            }),
            "encryption.nonce",
        ),
        (
            encrypted_with(|document| document["ciphertext"] = json!("")),
            "ciphertext",
        ),
        (
            encrypted_with(|document| document["ciphertext"] = json!("@@@")),
            "ciphertext",
        ),
        (
            encrypted_with(|document| {
                document.as_object_mut().unwrap().remove("ciphertext");
            }),
            "ciphertext",
        ),
    ];
    for (contents, expected) in cases {
        let message = rejected_encrypted(&contents, Some(PORTABLE_PASSPHRASE));
        assert!(
            message.contains(expected),
            "the error must name {expected}, got {message}"
        );
    }
    assert_eq!(snapshot(&store), before);
}

#[test]
fn the_decrypted_inner_document_is_validated_as_v1() {
    let invalid_inner = invalid(|document| {
        document["transactions"][0]["account_id"] = json!("0194f0a0-0000-7000-8000-0000000000ff");
    });
    let envelope = encrypt_backup_envelope(
        invalid_inner.as_bytes(),
        "passphrase",
        &PORTABLE_SALT,
        &PORTABLE_NONCE,
    )
    .expect("the envelope must encrypt");

    let message = rejected_encrypted(&envelope, Some("passphrase"));
    assert!(
        message.contains("transactions[0].account_id"),
        "the inner validation error must name the row: {message}"
    );

    let not_json =
        encrypt_backup_envelope(b"not json", "passphrase", &PORTABLE_SALT, &PORTABLE_NONCE)
            .expect("the envelope must encrypt");
    let message = rejected_encrypted(&not_json, Some("passphrase"));
    assert!(
        message.contains("JSON"),
        "the inner JSON error is surfaced: {message}"
    );
}

#[test]
fn the_ten_mebibyte_cap_applies_with_a_passphrase_too() {
    let dir = TempDir::new("backup-encrypted-size");
    let mut store = local_store(&dir, "EUR");
    let oversized = " ".repeat(MAX_BACKUP_BYTES + 1);
    let message = rejected_encrypted(&oversized, Some("passphrase"));
    assert!(
        message.contains("10 MiB"),
        "the input cap is named: {message}"
    );

    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: ACCOUNT_ID.to_string(),
            payload: account_payload("Everyday"),
        })
        .expect("the account must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Transaction,
            op: MutationOp::Create,
            entity_id: TRANSACTION_ID.to_string(),
            payload: json!({
                "account_id": ACCOUNT_ID,
                "date": "2026-12-02",
                "amount_minor": -1,
                "currency": "EUR",
                "counterparty": null,
                "description": "x".repeat(8_000_000),
                "category_id": null,
                "notes": null,
                "source": "desktop",
                "external_id": null
            }),
        })
        .expect("the transaction must write");
    let plaintext = store
        .export_backup("0.1.3")
        .expect("the plaintext document stays under the cap");
    assert!(
        serde_json::to_string(&plaintext.document)
            .expect("serialize")
            .len()
            < MAX_BACKUP_BYTES
    );
    let error = store
        .export_backup_with_passphrase("0.1.3", Some("correct horse battery staple"))
        .expect_err("the encrypted document must respect the output cap");
    assert!(matches!(error, StoreError::InvalidBackup(_)), "{error:?}");
    assert!(
        error.to_string().contains("10 MiB") || error.to_string().contains("restore limit"),
        "the output cap is named: {error}"
    );
}

#[test]
fn encryption_uses_fresh_random_salt_and_nonce_chunks() {
    // Two exports of the same ledger with the same passphrase must not share
    // a salt, a nonce or a ciphertext.
    let dir = TempDir::new("backup-encrypted-random");
    let store = local_store(&dir, "EUR");
    let first = store
        .export_backup_with_passphrase("0.1.3", Some("passphrase"))
        .expect("first export");
    let second = store
        .export_backup_with_passphrase("0.1.3", Some("passphrase"))
        .expect("second export");
    assert_ne!(
        first.document["encryption"]["salt"],
        second.document["encryption"]["salt"]
    );
    assert_ne!(
        first.document["encryption"]["nonce"],
        second.document["encryption"]["nonce"]
    );
    assert_ne!(first.document["ciphertext"], second.document["ciphertext"]);
    let first_salt = decode_base64(first.document["encryption"]["salt"].as_str().unwrap());
    let first_nonce = decode_base64(first.document["encryption"]["nonce"].as_str().unwrap());
    assert_eq!(first_salt.len(), crate::BACKUP_SALT_BYTES);
    assert_eq!(first_nonce.len(), crate::BACKUP_NONCE_BYTES);
}

#[test]
fn export_refuses_a_document_larger_than_the_restore_limit() {
    let dir = TempDir::new("backup-export-limit");
    let mut store = local_store(&dir, "EUR");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: ACCOUNT_ID.to_string(),
            payload: account_payload("Everyday"),
        })
        .expect("the account must write");
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Transaction,
            op: MutationOp::Create,
            entity_id: TRANSACTION_ID.to_string(),
            payload: json!({
                "account_id": ACCOUNT_ID,
                "date": "2026-12-02",
                "amount_minor": -1,
                "currency": "EUR",
                "counterparty": null,
                "description": "x".repeat(MAX_BACKUP_BYTES),
                "category_id": null,
                "notes": null,
                "source": "desktop",
                "external_id": null
            }),
        })
        .expect("the transaction must write");

    let error = store
        .export_backup("0.1.3")
        .expect_err("a document over the restore limit must not export");
    assert!(matches!(error, StoreError::InvalidBackup(_)));
    assert!(error.to_string().contains("restore limit"), "{error}");
}
#[test]
fn fx_rates_export_with_deterministic_order_and_round_trip() {
    let source = TempDir::new("backup-fx-rates-source");
    let mut source_store = local_store(&source, "USD");
    backup_ledger(&mut source_store);
    let entity = fx_rate_entity();
    for (id, from, to, date, micros) in [
        (FX_RATE_LATE_ID, "USD", "GBP", "2026-12-07", 850_000_i64),
        (FX_RATE_TIE_ID, "GBP", "EUR", "2026-12-08", 1_170_000_i64),
    ] {
        source_store
            .apply_local_write(LocalWriteRequest {
                entity,
                op: MutationOp::Create,
                entity_id: id.to_string(),
                payload: json!({
                    "from_currency": from,
                    "to_currency": to,
                    "rate_date": date,
                    "rate_micros": micros
                }),
            })
            .expect("the extra fx rate must write");
    }
    drop(source_store);
    {
        let conn = inspect_connection(&source.db());
        conn.execute(
            "UPDATE fx_rates SET created_at = '2026-12-09T00:00:00.000Z',
                    updated_at = '2026-12-09T00:00:00.000Z'
             WHERE id = ?1",
            [FX_RATE_ID],
        )
        .expect("the timestamp rewrite must run");
        conn.execute(
            "UPDATE fx_rates SET created_at = '2026-12-08T00:00:00.000Z',
                    updated_at = '2026-12-08T00:00:00.000Z'
             WHERE id IN (?1, ?2)",
            rusqlite::params![FX_RATE_LATE_ID, FX_RATE_TIE_ID],
        )
        .expect("the timestamp rewrite must run");
    }

    let source_store = LocalStore::open(source.db()).expect("reopen");
    let export = source_store
        .export_backup("0.1.3")
        .expect("the export must succeed");
    let rows = export.document["fx_rates"]
        .as_array()
        .expect("fx_rates must be exported as an array");
    let ids: Vec<&str> = rows
        .iter()
        .map(|row| row["id"].as_str().expect("every fx rate has an id"))
        .collect();
    assert_eq!(
        ids,
        vec![FX_RATE_LATE_ID, FX_RATE_TIE_ID, FX_RATE_ID],
        "fx_rates must be ordered by created_at, then id"
    );
    let row = rows
        .iter()
        .find(|row| row["id"] == json!(FX_RATE_ID))
        .expect("the fixture fx rate must be exported");
    assert_eq!(row["from_currency"], json!("EUR"));
    assert_eq!(row["to_currency"], json!("USD"));
    assert_eq!(row["rate_date"], json!("2026-12-06"));
    assert_eq!(row["rate_micros"], json!(1_085_000_i64));
    assert_eq!(row["version"], json!(1));
    assert_eq!(row["created_at"], json!("2026-12-09T00:00:00.000Z"));
    assert!(
        row.get("deleted_at").is_none(),
        "no tombstones are exported"
    );

    let mut document = export.document.clone();
    document["fx_rates"] = Value::Array(rows.iter().rev().cloned().collect());
    let contents = serde_json::to_string(&document).expect("the document must encode");
    let target = TempDir::new("backup-fx-rates-target");
    let mut target_store = local_store(&target, "EUR");
    let preview = target_store
        .preview_backup(&contents)
        .expect("the preview must accept fx_rates");
    assert_eq!(preview.counts.fx_rates, 3);
    let report = target_store
        .restore_backup(&contents)
        .expect("the restore must accept fx_rates");
    assert_eq!(report.counts, preview.counts);
    assert_eq!(report.counts.fx_rates, 3);
    let total_rows: usize = Entity::ALL
        .iter()
        .map(|entity| target_store.count_active(*entity).expect("rows") as usize)
        .sum();
    assert_eq!(
        report.counts.total(),
        total_rows,
        "the backup counts include the fx_rates rows"
    );
    for entity in Entity::ALL {
        assert_eq!(
            target_store.list_active(entity).expect("rows"),
            source_store.list_active(entity).expect("rows"),
            "a restored {} row must equal the exported one",
            entity.as_str()
        );
    }
    assert_eq!(
        target_store.pending_count().expect("pending"),
        total_rows as i64,
        "one create is queued per restored row, fx_rates included"
    );
    let pending_fx: Vec<String> = target_store
        .pending_mutations(100)
        .expect("pending")
        .into_iter()
        .filter(|mutation| mutation.entity == entity)
        .map(|mutation| mutation.entity_id)
        .collect();
    assert_eq!(
        pending_fx,
        vec![FX_RATE_LATE_ID, FX_RATE_TIE_ID, FX_RATE_ID],
        "the restore queues fx_rates in deterministic created_at/id order"
    );
    for pending in target_store.pending_mutations(100).expect("pending") {
        assert_eq!(pending.op, MutationOp::Create);
        assert_eq!(pending.base_version, 0);
        if pending.entity == entity {
            let mut keys: Vec<&str> = pending
                .payload
                .as_object()
                .expect("the create payload is an object")
                .keys()
                .map(String::as_str)
                .collect();
            keys.sort_unstable();
            assert_eq!(
                keys,
                vec![
                    "from_currency",
                    "rate_date",
                    "rate_micros",
                    "source",
                    "to_currency"
                ],
                "the fx_rate create payload matches FxRateCreate"
            );
        }
    }
}

#[test]
fn fx_rate_backup_preserves_the_online_source() {
    let source = TempDir::new("backup-fx-source");
    let mut store = local_store(&source, "EUR");
    store
        .apply_local_write(LocalWriteRequest {
            entity: fx_rate_entity(),
            op: MutationOp::Create,
            entity_id: FX_RATE_ID.to_string(),
            payload: json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-06",
                "rate_micros": 1_085_000_i64,
                "source": "open.er-api.com"
            }),
        })
        .expect("the online rate must write");
    let export = store.export_backup("0.7.0").expect("export");
    assert_eq!(
        export.document["fx_rates"][0]["source"],
        json!("open.er-api.com")
    );
    let contents = serde_json::to_string(&export.document).expect("encode");
    let target = TempDir::new("backup-fx-source-target");
    let mut restored = local_store(&target, "EUR");
    restored.restore_backup(&contents).expect("restore");
    let rows = restored
        .list_active(fx_rate_entity())
        .expect("restored fx rates");
    assert_eq!(rows[0]["source"], json!("open.er-api.com"));
}

#[test]
fn a_backup_without_fx_rates_restores_as_empty() {
    let dir = TempDir::new("backup-old-without-fx");
    let mut store = local_store(&dir, "EUR");
    let mut document = backup_document();
    document
        .as_object_mut()
        .expect("the fixture is an object")
        .remove("fx_rates");
    let contents = serde_json::to_string(&document).expect("the fixture must encode");

    let preview = store
        .preview_backup(&contents)
        .expect("an older backup without fx_rates must preview");
    assert_eq!(preview.counts.total(), 7);
    assert_eq!(preview.counts.fx_rates, 0);

    let report = store
        .restore_backup(&contents)
        .expect("an older backup without fx_rates must restore");
    assert_eq!(report.counts.total(), 7);
    assert_eq!(report.counts.fx_rates, 0);
    let entity = fx_rate_entity();
    assert_eq!(
        store.count_active(entity).expect("fx_rates"),
        0,
        "a missing fx_rates array restores as empty"
    );
    assert_eq!(store.pending_count().expect("pending"), 7);
    assert!(store
        .pending_mutations(100)
        .expect("pending")
        .iter()
        .all(|mutation| mutation.entity != entity));

    let mut null_document = backup_document();
    null_document["fx_rates"] = Value::Null;
    let message = rejected(
        &mut store,
        &serde_json::to_string(&null_document).expect("encode"),
    );
    assert!(
        message.contains("fx_rates"),
        "a present fx_rates key must be an array, got {message}"
    );
}

#[test]
fn an_encrypted_old_backup_without_fx_rates_restores_as_empty() {
    let dir = TempDir::new("backup-old-no-fx-encrypted");
    let mut store = local_store(&dir, "EUR");
    let mut document = backup_document();
    document
        .as_object_mut()
        .expect("the fixture is an object")
        .remove("fx_rates");
    let plaintext = serde_json::to_string(&document).expect("encode");
    let envelope = crate::encrypt_backup_envelope(
        plaintext.as_bytes(),
        "passphrase",
        &PORTABLE_SALT,
        &PORTABLE_NONCE,
    )
    .expect("the fixture must encrypt");
    let preview = store
        .preview_backup_with_passphrase(&envelope, Some("passphrase"))
        .expect("the encrypted old backup must preview");
    assert!(preview.encrypted);
    assert_eq!(preview.counts.fx_rates, 0);
    let report = store
        .restore_backup_with_passphrase(&envelope, Some("passphrase"))
        .expect("the encrypted old backup must restore");
    assert_eq!(report.counts.total(), 7);
    assert_eq!(report.counts.fx_rates, 0);
    assert_eq!(store.count_active(fx_rate_entity()).expect("fx_rates"), 0);
}

#[test]
fn fx_rate_backup_rows_are_validated_with_their_paths() {
    let dir = TempDir::new("backup-fx-validate");
    let mut store = local_store(&dir, "EUR");
    let before = snapshot(&store);
    let cases: Vec<(String, &str)> = vec![
        (
            invalid(|document| {
                document["fx_rates"] = json!({});
            }),
            "fx_rates",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["id"] = json!(FX_RATE_ID.to_uppercase());
            }),
            "fx_rates[0].id",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["from_currency"] = json!("eur");
            }),
            "fx_rates[0].from_currency",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["to_currency"] = json!("US");
            }),
            "fx_rates[0].to_currency",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["to_currency"] = json!("EUR");
            }),
            "fx_rates[0].from_currency",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["rate_date"] = json!("2026-02-30");
            }),
            "fx_rates[0].rate_date",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["rate_micros"] = json!(0);
            }),
            "fx_rates[0].rate_micros",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["rate_micros"] = json!(-5);
            }),
            "fx_rates[0].rate_micros",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["rate_micros"] = json!(1.5);
            }),
            "fx_rates[0].rate_micros",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["from_currency"] = Value::Null;
            }),
            "fx_rates[0].from_currency",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["created_at"] = json!("2026-12-01 00:00:00");
            }),
            "fx_rates[0].created_at",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["updated_at"] = Value::Null;
            }),
            "fx_rates[0].updated_at",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["deleted_at"] = json!("2026-12-10T00:00:00.000Z");
            }),
            "fx_rates[0].deleted_at",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["source"] = json!("");
            }),
            "fx_rates[0].source",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["source"] = json!("x".repeat(41));
            }),
            "fx_rates[0].source",
        ),
        (
            invalid(|document| {
                document["fx_rates"][0]["source"] = json!(7);
            }),
            "fx_rates[0].source",
        ),
        (
            invalid(|document| {
                let mut second = document["fx_rates"][0].clone();
                second["id"] = json!(FX_RATE_LATE_ID);
                document["fx_rates"]
                    .as_array_mut()
                    .expect("fx_rates array")
                    .push(second);
            }),
            "fx_rates[1].from_currency",
        ),
    ];
    for (contents, path) in cases {
        let message = rejected(&mut store, &contents);
        assert!(
            message.contains(path),
            "the error must name {path}, got {message}"
        );
    }
    assert_eq!(snapshot(&store), before);
}

#[test]
fn a_backup_round_trips_buckets_priorities_weekly_budgets_transfers_and_wide_currencies() {
    let source = TempDir::new("backup-wide-source");
    let mut source_store = local_store(&source, "USDC");
    source_store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Category,
            op: MutationOp::Create,
            entity_id: CATEGORY_ID.to_string(),
            payload: json!({
                "parent_id": null,
                "name": "Ocio",
                "kind": "expense",
                "color": null,
                "bucket": "wants"
            }),
        })
        .expect("category");
    source_store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: ACCOUNT_ID.to_string(),
            payload: json!({
                "name": "Fondo",
                "type": "savings",
                "currency": "USDC",
                "institution": null,
                "opening_balance_minor": 0,
                "archived_at": null
            }),
        })
        .expect("account");
    source_store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Budget,
            op: MutationOp::Create,
            entity_id: BUDGET_ID.to_string(),
            payload: json!({
                "category_id": CATEGORY_ID,
                "period": "week",
                "amount_minor": 1_200,
                "currency": "USDC",
                "rollover": false
            }),
        })
        .expect("budget");
    source_store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Goal,
            op: MutationOp::Create,
            entity_id: GOAL_ID.to_string(),
            payload: json!({
                "name": "Meta",
                "target_minor": 240_000,
                "currency": "USDC",
                "target_date": "2027-01-31",
                "account_id": ACCOUNT_ID,
                "priority": 7
            }),
        })
        .expect("goal");
    source_store
        .apply_batch(
            &[crate::RemoteChange {
                seq: 1,
                entity: Entity::Transaction,
                entity_id: TRANSACTION_ID.to_string(),
                op: MutationOp::Create,
                version: 1,
                payload: json!({
                    "account_id": ACCOUNT_ID,
                    "date": "2026-12-01",
                    "amount_minor": -1_200,
                    "currency": "USDC",
                    "counterparty": "Mercado",
                    "source": "transfer",
                    "transfer_id": "0194f0a0-0000-7000-8000-000000000099"
                }),
            }],
            1,
        )
        .expect("transfer row");

    let export = source_store.export_backup("0.8.1").expect("export");
    assert_eq!(export.document["profile"]["base_currency"], json!("USDC"));
    let find = |array: &str, id: &str| -> Value {
        export.document[array]
            .as_array()
            .expect("array")
            .iter()
            .find(|row| row["id"] == json!(id))
            .expect("row")
            .clone()
    };
    assert_eq!(find("categories", CATEGORY_ID)["bucket"], json!("wants"));
    assert_eq!(find("goals", GOAL_ID)["priority"], json!(7));
    assert_eq!(find("budgets", BUDGET_ID)["period"], json!("week"));
    assert_eq!(
        find("transactions", TRANSACTION_ID)["transfer_id"],
        json!("0194f0a0-0000-7000-8000-000000000099")
    );
    let contents = serde_json::to_string(&export.document).expect("encode");

    let target = TempDir::new("backup-wide-target");
    let mut target_store = local_store(&target, "EUR");
    let preview = target_store
        .preview_backup(&contents)
        .expect("the preview accepts the widened fields");
    assert_eq!(preview.base_currency, "USDC");
    target_store.restore_backup(&contents).expect("restore");
    let goal = target_store
        .entity_json(Entity::Goal, GOAL_ID)
        .expect("read")
        .expect("goal");
    assert_eq!(goal["priority"], json!(7));
    let category = target_store
        .entity_json(Entity::Category, CATEGORY_ID)
        .expect("read")
        .expect("category");
    assert_eq!(category["bucket"], json!("wants"));
    let transaction = target_store
        .entity_json(Entity::Transaction, TRANSACTION_ID)
        .expect("read")
        .expect("transaction");
    assert_eq!(
        transaction["transfer_id"],
        json!("0194f0a0-0000-7000-8000-000000000099")
    );
}
