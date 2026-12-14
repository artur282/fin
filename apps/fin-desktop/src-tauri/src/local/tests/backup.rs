//! Local backup export, validation and atomic restore.

use serde_json::{json, Value};

use super::{account_payload, TempDir, ACCOUNT_ID, CATEGORY_ID, CHILD_CATEGORY_ID, TRANSACTION_ID};
use crate::{
    Entity, LocalStore, LocalWriteRequest, MutationOp, ProfileMode, StoreError, MAX_BACKUP_BYTES,
    NOT_LOCAL_PROFILE_MESSAGE,
};

const SUBSCRIPTION_ID: &str = "0194f0a0-0000-7000-8000-000000000031";
const BUDGET_ID: &str = "0194f0a0-0000-7000-8000-000000000032";
const GOAL_ID: &str = "0194f0a0-0000-7000-8000-000000000033";
const PROFILE_ID: &str = "0194f0a0-0000-7000-8000-000000000034";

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
        let conn = rusqlite::Connection::open(dir.db()).expect("the fixture must open");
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
        7,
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
                document["accounts"][0]["currency"] = json!("EURO");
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
                document["budgets"][0]["period"] = json!("week");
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
    assert!(!account
        .payload
        .as_object()
        .expect("the create payload is an object")
        .contains_key("archived"));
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
