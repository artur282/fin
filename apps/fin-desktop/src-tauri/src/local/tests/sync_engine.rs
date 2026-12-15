//! The sync engine against a fake API.
//!
//! Every test drives the real [`SyncRunner`] and the real store; only the three
//! network calls are faked, so loop guards, batching and failure atomicity are
//! observed through the same code the desktop shell will run.

use std::collections::VecDeque;

use serde_json::json;
use uuid::Uuid;

use super::{
    account_payload, category_payload, fx_rate_entity, fx_rate_payload_for, TempDir, ACCOUNT_ID,
    CATEGORY_ID,
};
use crate::{
    AppliedMutation, BootstrapResponse, BootstrapSnapshot, ConflictEntry, EnqueueOutcome, Entity,
    LocalStore, LocalWriteRequest, MutationOp, NewMutation, PullChange, PullResponse, PushRequest,
    PushResponse, RemoteChange, SyncApi, SyncError, SyncRunner, SyncSummary, PULL_PAGE, PUSH_BATCH,
};

#[derive(Debug)]
enum Call {
    Bootstrap,
    Push(PushRequest),
    Pull { since: i64, limit: u32 },
}

type ApiResult<T> = std::result::Result<T, SyncError>;

#[derive(Debug, Default)]
struct FakeApi {
    bootstrap: Option<ApiResult<BootstrapResponse>>,
    pushes: VecDeque<ApiResult<PushResponse>>,
    pulls: VecDeque<ApiResult<PullResponse>>,
    calls: Vec<Call>,
}

impl FakeApi {
    fn count(&self, predicate: impl Fn(&Call) -> bool) -> usize {
        self.calls.iter().filter(|call| predicate(call)).count()
    }

    fn pull_cursors(&self) -> Vec<i64> {
        self.calls
            .iter()
            .filter_map(|call| match call {
                Call::Pull { since, .. } => Some(*since),
                _ => None,
            })
            .collect()
    }
}

impl SyncApi for FakeApi {
    fn bootstrap(&mut self) -> ApiResult<BootstrapResponse> {
        self.calls.push(Call::Bootstrap);
        self.bootstrap
            .take()
            .unwrap_or_else(|| Ok(BootstrapResponse::default()))
    }

    fn push(&mut self, request: &PushRequest) -> ApiResult<PushResponse> {
        self.calls.push(Call::Push(request.clone()));
        self.pushes
            .pop_front()
            .unwrap_or_else(|| Ok(PushResponse::default()))
    }

    fn pull(&mut self, since: i64, limit: u32) -> ApiResult<PullResponse> {
        self.calls.push(Call::Pull { since, limit });
        self.pulls.pop_front().unwrap_or_else(|| {
            Ok(PullResponse {
                next_seq: since,
                ..PullResponse::default()
            })
        })
    }
}

fn bootstrapped_store(dir: &TempDir, last_seq: i64) -> LocalStore {
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .replace_from_bootstrap(&BootstrapSnapshot {
            last_seq,
            ..BootstrapSnapshot::default()
        })
        .expect("the fixture store must bootstrap");
    store
}

fn applied_response(mutation_id: &str, entity_id: &str, version: i64) -> PushResponse {
    PushResponse {
        applied: vec![AppliedMutation {
            mutation_id: mutation_id.to_string(),
            entity_id: entity_id.to_string(),
            version,
            seq: None,
            duplicate: false,
        }],
        conflicts: Vec::new(),
        next_seq: version,
    }
}

fn queue_create(
    store: &mut LocalStore,
    entity: Entity,
    entity_id: &str,
    payload: serde_json::Value,
) -> String {
    let queued = store
        .enqueue(NewMutation {
            entity,
            entity_id: entity_id.to_string(),
            op: MutationOp::Create,
            base_version: 0,
            payload,
        })
        .expect("a create must queue");
    let EnqueueOutcome::Queued { mutation_id, .. } = queued else {
        panic!("a create must queue");
    };
    mutation_id
}

#[test]
fn a_first_sync_bootstraps_then_pushes_and_pulls() {
    let dir = TempDir::new("sync-happy");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let mut api = FakeApi {
        bootstrap: Some(Ok(BootstrapResponse {
            accounts: vec![account_payload("Everyday")],
            last_seq: 5,
            ..BootstrapResponse::default()
        })),
        ..FakeApi::default()
    };
    api.pulls.push_back(Ok(PullResponse {
        next_seq: 5,
        has_more: false,
        changes: Vec::new(),
    }));

    let first = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("the first sync must finish");
    assert_eq!(
        first,
        SyncSummary {
            bootstrapped: true,
            pushed: 0,
            pulled: 0,
            conflicts: 0
        }
    );
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
    assert_eq!(store.last_seq().expect("cursor"), 5);
    assert!(store.bootstrap_done().expect("bootstrap marker"));

    // A local create leaves no mirror row, so the pull that follows is what
    // lands it. The page also carries a remote edit from another device.
    let mutation_id = queue_create(
        &mut store,
        Entity::Category,
        CATEGORY_ID,
        category_payload("Food"),
    );
    api.pushes
        .push_back(Ok(applied_response(&mutation_id, CATEGORY_ID, 1)));
    let mut updated = account_payload("Renamed");
    updated["version"] = json!(2);
    api.pulls.push_back(Ok(PullResponse {
        changes: vec![
            PullChange {
                seq: 6,
                entity: "category".to_string(),
                entity_id: CATEGORY_ID.to_string(),
                op: "create".to_string(),
                version: 1,
                payload: category_payload("Food"),
                deleted_at: None,
            },
            PullChange {
                seq: 7,
                entity: "account".to_string(),
                entity_id: ACCOUNT_ID.to_string(),
                op: "update".to_string(),
                version: 2,
                payload: updated,
                deleted_at: None,
            },
        ],
        next_seq: 7,
        has_more: false,
    }));

    let second = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("the second sync must finish");
    assert_eq!(
        second,
        SyncSummary {
            bootstrapped: false,
            pushed: 1,
            pulled: 2,
            conflicts: 0
        }
    );
    assert_eq!(store.pending_count().expect("pending count"), 0);
    assert_eq!(store.count_active(Entity::Category).expect("categories"), 1);
    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(row["name"], json!("Renamed"));
    assert_eq!(row["version"], json!(2));
    assert_eq!(store.last_seq().expect("cursor"), 7);
    assert_eq!(api.pull_cursors(), vec![5, 5]);
}

#[test]
fn push_then_pull_applies_the_server_payload_at_the_same_version() {
    let dir = TempDir::new("sync-push-pull-update");
    let mut store = bootstrapped_store(&dir, 0);
    store
        .apply_batch(
            &[RemoteChange {
                seq: 1,
                entity: Entity::Account,
                entity_id: ACCOUNT_ID.to_string(),
                op: MutationOp::Create,
                version: 1,
                payload: account_payload("Before"),
            }],
            1,
        )
        .expect("seed the mirror");
    let queued = store
        .enqueue(NewMutation {
            entity: Entity::Account,
            entity_id: ACCOUNT_ID.to_string(),
            op: MutationOp::Update,
            base_version: 1,
            payload: account_payload("Local edit"),
        })
        .expect("queue the update");
    let EnqueueOutcome::Queued { mutation_id, .. } = queued else {
        panic!("an update must queue");
    };

    let mut api = FakeApi::default();
    api.pushes
        .push_back(Ok(applied_response(&mutation_id, ACCOUNT_ID, 2)));
    api.pulls.push_back(Ok(PullResponse {
        changes: vec![PullChange {
            seq: 2,
            entity: "account".to_string(),
            entity_id: ACCOUNT_ID.to_string(),
            op: "update".to_string(),
            version: 2,
            payload: account_payload("Server payload"),
            deleted_at: None,
        }],
        next_seq: 2,
        has_more: false,
    }));

    let summary = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("the sync must finish");
    assert_eq!(summary.pushed, 1);
    assert_eq!(summary.pulled, 1);

    let row = store
        .entity_json(Entity::Account, ACCOUNT_ID)
        .expect("read")
        .expect("the row must exist");
    assert_eq!(
        row["name"],
        json!("Server payload"),
        "the pull change at the pushed version must land its payload"
    );
    assert_eq!(row["version"], json!(2));
}

#[test]
fn push_batches_the_outbox_by_one_hundred() {
    let dir = TempDir::new("sync-batches");
    let mut store = bootstrapped_store(&dir, 0);
    let mut queued = Vec::new();
    for _ in 0..(PUSH_BATCH + 50) {
        let entity_id = uuid::Uuid::now_v7().to_string();
        let mutation_id = queue_create(
            &mut store,
            Entity::Account,
            &entity_id,
            account_payload("Offline"),
        );
        queued.push((mutation_id, entity_id));
    }
    assert_eq!(store.pending_count().expect("pending count"), 150);

    let mut api = FakeApi::default();
    for batch in [&queued[..100], &queued[100..]] {
        api.pushes.push_back(Ok(PushResponse {
            applied: batch
                .iter()
                .map(|(mutation_id, entity_id)| AppliedMutation {
                    mutation_id: mutation_id.clone(),
                    entity_id: entity_id.clone(),
                    version: 1,
                    seq: None,
                    duplicate: false,
                })
                .collect(),
            conflicts: Vec::new(),
            next_seq: 150,
        }));
    }
    api.pulls.push_back(Ok(PullResponse::default()));

    let summary = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("the batched push must finish");
    assert_eq!(summary.pushed, 150);
    assert!(!summary.bootstrapped);
    assert_eq!(store.pending_count().expect("pending count"), 0);

    let sizes: Vec<usize> = api
        .calls
        .iter()
        .filter_map(|call| match call {
            Call::Push(request) => Some(request.mutations.len()),
            _ => None,
        })
        .collect();
    assert_eq!(sizes, vec![100, 50]);
}

#[test]
fn bootstrap_waits_for_an_empty_outbox() {
    let dir = TempDir::new("sync-bootstrap-pending");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let mutation_id = queue_create(
        &mut store,
        Entity::Account,
        ACCOUNT_ID,
        account_payload("Offline"),
    );

    let mut api = FakeApi {
        bootstrap: Some(Ok(BootstrapResponse {
            accounts: vec![account_payload("Server")],
            last_seq: 4,
            ..BootstrapResponse::default()
        })),
        ..FakeApi::default()
    };
    api.pushes
        .push_back(Ok(applied_response(&mutation_id, ACCOUNT_ID, 1)));
    api.pulls.push_back(Ok(PullResponse {
        next_seq: 4,
        ..PullResponse::default()
    }));

    let first = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("the first sync must finish");
    assert!(!first.bootstrapped);
    assert_eq!(first.pushed, 1);
    assert!(!store.bootstrap_done().expect("bootstrap marker"));
    assert_eq!(api.count(|call| matches!(call, Call::Bootstrap)), 0);

    api.pulls.push_back(Ok(PullResponse {
        next_seq: 4,
        ..PullResponse::default()
    }));
    let second = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("the second sync must finish");
    assert!(second.bootstrapped);
    assert!(store.bootstrap_done().expect("bootstrap marker"));
    assert_eq!(api.count(|call| matches!(call, Call::Bootstrap)), 1);
}

#[test]
fn a_push_conflict_drains_the_outbox_and_is_counted() {
    let dir = TempDir::new("sync-conflict");
    let mut store = bootstrapped_store(&dir, 0);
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

    let mut api = FakeApi::default();
    api.pushes.push_back(Ok(PushResponse {
        applied: Vec::new(),
        conflicts: vec![ConflictEntry {
            mutation_id: mutation_id.clone(),
            server_version: Some(4),
            server_payload: Some(json!({ "name": "Theirs" })),
            reason: "version_conflict".to_string(),
        }],
        next_seq: 4,
    }));
    api.pulls.push_back(Ok(PullResponse::default()));

    let summary = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("a conflicted push must still complete");
    assert_eq!(summary.pushed, 0);
    assert_eq!(summary.conflicts, 1);
    assert_eq!(store.pending_count().expect("pending count"), 0);
    assert_eq!(store.conflict_count().expect("conflict count"), 1);
}

#[test]
fn the_push_loop_ends_when_the_server_reports_nothing() {
    let dir = TempDir::new("sync-no-progress");
    let mut store = bootstrapped_store(&dir, 0);
    queue_create(
        &mut store,
        Entity::Account,
        ACCOUNT_ID,
        account_payload("Offline"),
    );

    let mut api = FakeApi::default();
    api.pushes.push_back(Ok(PushResponse::default()));
    api.pulls.push_back(Ok(PullResponse::default()));

    let summary = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("an empty push response must end the loop");
    assert_eq!(summary.pushed, 0);
    assert_eq!(summary.conflicts, 0);
    assert_eq!(store.pending_count().expect("pending count"), 1);
    assert_eq!(api.count(|call| matches!(call, Call::Push(_))), 1);
}

#[test]
fn pull_pages_until_has_more_is_false() {
    let dir = TempDir::new("sync-pages");
    let mut store = bootstrapped_store(&dir, 0);
    let mut api = FakeApi::default();
    api.pulls.push_back(Ok(PullResponse {
        changes: vec![
            PullChange {
                seq: 1,
                entity: "account".to_string(),
                entity_id: ACCOUNT_ID.to_string(),
                op: "create".to_string(),
                version: 1,
                payload: account_payload("Everyday"),
                deleted_at: None,
            },
            PullChange {
                seq: 2,
                entity: "category".to_string(),
                entity_id: CATEGORY_ID.to_string(),
                op: "create".to_string(),
                version: 1,
                payload: category_payload("Food"),
                deleted_at: None,
            },
        ],
        next_seq: 2,
        has_more: true,
    }));
    api.pulls.push_back(Ok(PullResponse {
        changes: Vec::new(),
        next_seq: 2,
        has_more: false,
    }));

    let summary = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("a paginated pull must finish");
    assert_eq!(summary.pulled, 2);
    assert_eq!(store.last_seq().expect("cursor"), 2);
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
    assert_eq!(store.count_active(Entity::Category).expect("categories"), 1);
    assert_eq!(api.pull_cursors(), vec![0, 2]);

    let limits: Vec<u32> = api
        .calls
        .iter()
        .filter_map(|call| match call {
            Call::Pull { limit, .. } => Some(*limit),
            _ => None,
        })
        .collect();
    assert_eq!(limits, vec![PULL_PAGE, PULL_PAGE]);
}

#[test]
fn the_pull_loop_ends_when_the_cursor_does_not_advance() {
    let dir = TempDir::new("sync-stuck-cursor");
    let mut store = bootstrapped_store(&dir, 0);
    let mut api = FakeApi::default();
    api.pulls.push_back(Ok(PullResponse {
        changes: Vec::new(),
        next_seq: 0,
        has_more: true,
    }));

    let summary = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("a stuck cursor must end the loop");
    assert_eq!(summary.pulled, 0);
    assert_eq!(store.last_seq().expect("cursor"), 0);
    assert_eq!(api.count(|call| matches!(call, Call::Pull { .. })), 1);
}

#[test]
fn a_failed_push_leaves_the_outbox_and_the_cursor_untouched() {
    let dir = TempDir::new("sync-push-failure");
    let mut store = bootstrapped_store(&dir, 4);
    queue_create(
        &mut store,
        Entity::Account,
        ACCOUNT_ID,
        account_payload("Offline"),
    );

    let mut api = FakeApi::default();
    api.pushes.push_back(Err(SyncError::Status {
        status: 500,
        body: "server exploded".to_string(),
    }));

    let error = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect_err("a failed push must fail the pass");
    assert!(
        matches!(error, SyncError::Status { status: 500, .. }),
        "unexpected error: {error}"
    );
    assert_eq!(store.pending_count().expect("pending count"), 1);
    assert_eq!(store.last_seq().expect("cursor"), 4);
    assert_eq!(api.count(|call| matches!(call, Call::Pull { .. })), 0);
}

#[test]
fn a_failed_pull_leaves_the_cursor_untouched() {
    let dir = TempDir::new("sync-pull-failure");
    let mut store = bootstrapped_store(&dir, 3);
    let mut api = FakeApi::default();
    api.pulls
        .push_back(Err(SyncError::Transport("connection refused".to_string())));

    let error = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect_err("a failed pull must fail the pass");
    assert!(
        matches!(error, SyncError::Transport(_)),
        "unexpected error: {error}"
    );
    assert_eq!(store.last_seq().expect("cursor"), 3);
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 0);
}

#[test]
fn a_failed_bootstrap_leaves_the_mirror_untouched() {
    let dir = TempDir::new("sync-bootstrap-failure");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let mut api = FakeApi {
        bootstrap: Some(Err(SyncError::Status {
            status: 401,
            body: "unauthorized".to_string(),
        })),
        ..FakeApi::default()
    };

    let error = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect_err("a failed bootstrap must fail the pass");
    assert!(
        matches!(error, SyncError::Status { status: 401, .. }),
        "unexpected error: {error}"
    );
    assert!(!store.bootstrap_done().expect("bootstrap marker"));
    assert_eq!(store.last_seq().expect("cursor"), 0);
    assert_eq!(store.count_active(Entity::Account).expect("accounts"), 0);
    assert_eq!(api.count(|call| matches!(call, Call::Pull { .. })), 0);
}

#[test]
fn an_unknown_entity_in_a_pull_page_fails_without_moving_the_cursor() {
    let dir = TempDir::new("sync-decode");
    let mut store = bootstrapped_store(&dir, 2);
    let mut api = FakeApi::default();
    api.pulls.push_back(Ok(PullResponse {
        changes: vec![PullChange {
            seq: 3,
            entity: "invoice".to_string(),
            entity_id: ACCOUNT_ID.to_string(),
            op: "create".to_string(),
            version: 1,
            payload: json!({}),
            deleted_at: None,
        }],
        next_seq: 3,
        has_more: false,
    }));

    let error = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect_err("an unknown entity must fail the pass");
    assert!(
        matches!(error, SyncError::Decode(_)),
        "unexpected error: {error}"
    );
    assert_eq!(store.last_seq().expect("cursor"), 2);
}

#[test]
fn an_upload_pushes_every_mutation_before_it_bootstraps() {
    let dir = TempDir::new("sync-upload");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let local_id = Uuid::now_v7().to_string();
    let write = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: local_id.clone(),
            payload: json!({
                "name": "Local cash",
                "type": "cash",
                "currency": "EUR",
                "opening_balance_minor": 0
            }),
        })
        .expect("the local account must write");

    let mut api = FakeApi {
        bootstrap: Some(Ok(BootstrapResponse {
            accounts: vec![account_payload("Uploaded")],
            last_seq: 4,
            ..BootstrapResponse::default()
        })),
        ..FakeApi::default()
    };
    api.pushes
        .push_back(Ok(applied_response(&write.mutation_id, &local_id, 1)));
    api.pulls.push_back(Ok(PullResponse {
        next_seq: 4,
        ..PullResponse::default()
    }));

    let summary = SyncRunner::new(&mut api, &mut store)
        .upload()
        .expect("the upload must finish");
    assert_eq!(
        summary,
        SyncSummary {
            bootstrapped: true,
            pushed: 1,
            pulled: 0,
            conflicts: 0,
        }
    );
    let kinds: Vec<&str> = api
        .calls
        .iter()
        .map(|call| match call {
            Call::Push(_) => "push",
            Call::Bootstrap => "bootstrap",
            Call::Pull { .. } => "pull",
        })
        .collect();
    assert_eq!(
        kinds,
        vec!["push", "bootstrap", "pull"],
        "the outbox is pushed before the destructive bootstrap"
    );

    assert_eq!(store.pending_count().expect("pending"), 0);
    let accounts = store.list_active(Entity::Account).expect("accounts");
    assert_eq!(accounts.len(), 1);
    assert_eq!(accounts[0]["name"], json!("Uploaded"));
    assert!(store.bootstrap_done().expect("bootstrap marker"));
}

#[test]
fn an_upload_the_server_does_not_accept_keeps_the_local_ledger() {
    let dir = TempDir::new("sync-upload-refused");
    let mut store = LocalStore::open(dir.db()).expect("open");
    let local_id = Uuid::now_v7().to_string();
    store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: local_id.clone(),
            payload: json!({
                "name": "Local cash",
                "type": "cash",
                "currency": "EUR",
                "opening_balance_minor": 0
            }),
        })
        .expect("the local account must write");

    // A server that accepts nothing and reports nothing: the outbox stays
    // queued, so the bootstrap replacement must refuse to run.
    let mut api = FakeApi {
        bootstrap: Some(Ok(BootstrapResponse {
            accounts: vec![account_payload("Theirs")],
            last_seq: 2,
            ..BootstrapResponse::default()
        })),
        ..FakeApi::default()
    };

    let error = SyncRunner::new(&mut api, &mut store)
        .upload()
        .expect_err("a bootstrap over a non-empty outbox must fail");
    assert!(
        matches!(
            error,
            SyncError::Store(crate::StoreError::InvalidBootstrap { pending: 1 })
        ),
        "unexpected error: {error:?}"
    );
    assert!(
        !api.calls
            .iter()
            .any(|call| matches!(call, Call::Pull { .. })),
        "a failed upload must not pull"
    );
    let push_index = api
        .calls
        .iter()
        .position(|call| matches!(call, Call::Push(_)))
        .expect("the outbox must be pushed");
    let bootstrap_index = api
        .calls
        .iter()
        .position(|call| matches!(call, Call::Bootstrap))
        .expect("the bootstrap must be requested");
    assert!(
        push_index < bootstrap_index,
        "the push precedes the bootstrap: {:?}",
        api.calls
    );

    let accounts = store.list_active(Entity::Account).expect("accounts");
    assert_eq!(accounts.len(), 1);
    assert_eq!(accounts[0]["name"], json!("Local cash"));
    assert_eq!(store.pending_count().expect("pending"), 1);
    assert!(!store.bootstrap_done().expect("bootstrap marker"));
}
#[test]
fn an_upload_stops_before_the_bootstrap_when_a_mutation_conflicts() {
    let dir = TempDir::new("sync-upload-conflict");
    let mut store = LocalStore::open(dir.db()).expect("open");
    store
        .init_local_profile(crate::DEFAULT_BASE_CURRENCY)
        .expect("the local profile must exist");
    let local_id = Uuid::now_v7().to_string();
    let write = store
        .apply_local_write(LocalWriteRequest {
            entity: Entity::Account,
            op: MutationOp::Create,
            entity_id: local_id.clone(),
            payload: json!({
                "name": "Local cash",
                "type": "cash",
                "currency": "EUR",
                "opening_balance_minor": 0
            }),
        })
        .expect("the local account must write");

    let pending = store.pending_mutations(100).expect("the outbox must read");
    assert_eq!(pending.len(), 9, "the seed plus the new account");
    let mut response = PushResponse::default();
    for mutation in pending {
        if mutation.mutation_id == write.mutation_id {
            response.conflicts.push(ConflictEntry {
                mutation_id: mutation.mutation_id,
                server_version: None,
                server_payload: None,
                reason: "duplicate_external_id".to_string(),
            });
        } else {
            response.applied.push(AppliedMutation {
                mutation_id: mutation.mutation_id,
                entity_id: mutation.entity_id,
                version: 1,
                seq: None,
                duplicate: false,
            });
        }
    }
    let mut api = FakeApi {
        bootstrap: Some(Ok(BootstrapResponse {
            accounts: vec![account_payload("Theirs")],
            last_seq: 3,
            ..BootstrapResponse::default()
        })),
        ..FakeApi::default()
    };
    api.pushes.push_back(Ok(response));

    let error = SyncRunner::new(&mut api, &mut store)
        .upload()
        .expect_err("a conflicted upload must stop");
    assert!(
        matches!(error, SyncError::UploadConflict { conflicts: 1 }),
        "unexpected error: {error:?}"
    );
    assert!(
        error.to_string().contains("1 mutation(s)"),
        "the error names the conflict count: {error}"
    );
    assert!(
        !api.calls.iter().any(|call| matches!(call, Call::Bootstrap)),
        "a conflicted upload must never bootstrap: {:?}",
        api.calls
    );
    assert!(
        !api.calls
            .iter()
            .any(|call| matches!(call, Call::Pull { .. })),
        "a conflicted upload must not pull: {:?}",
        api.calls
    );

    let accounts = store.list_active(Entity::Account).expect("accounts");
    assert_eq!(
        accounts.len(),
        2,
        "the seed account and the local row survive"
    );
    assert!(
        accounts
            .iter()
            .any(|row| row["name"] == json!("Local cash")),
        "the rejected row stays in the mirror: {accounts:?}"
    );
    assert_eq!(
        store.count_active(Entity::Category).expect("categories"),
        7,
        "the rest of the local ledger is intact"
    );
    assert_eq!(store.conflict_count().expect("conflicts"), 1);
    assert_eq!(store.pending_count().expect("pending"), 0);
    assert!(!store.bootstrap_done().expect("bootstrap marker"));
    assert_eq!(
        store.profile().expect("profile").expect("profile").mode,
        crate::ProfileMode::Local,
        "the local profile is untouched"
    );
}
#[test]
fn fx_rate_mutations_push_and_pull_round_trip() {
    let dir = TempDir::new("sync-fx-rate");
    let mut store = bootstrapped_store(&dir, 0);
    let entity = fx_rate_entity();
    let entity_id = "0194f0a0-0000-7000-8000-0000000000c1";

    let created = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Create,
            entity_id: entity_id.to_string(),
            payload: json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1_085_000_i64
            }),
        })
        .expect("create fx rate");
    let mut api = FakeApi::default();
    api.pushes
        .push_back(Ok(applied_response(&created.mutation_id, entity_id, 1)));
    api.pulls.push_back(Ok(PullResponse {
        changes: vec![PullChange {
            seq: 1,
            entity: "fx_rate".to_string(),
            entity_id: entity_id.to_string(),
            op: "create".to_string(),
            version: 1,
            payload: fx_rate_payload_for(entity_id, 1, 1_085_000),
            deleted_at: None,
        }],
        next_seq: 1,
        has_more: false,
    }));

    let summary = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("the create sync must finish");
    assert_eq!(summary.pushed, 1);
    assert_eq!(summary.pulled, 1);
    assert_eq!(store.pending_count().expect("pending"), 0);
    let row = store
        .entity_json(entity, entity_id)
        .expect("read")
        .expect("the fx rate must exist");
    assert_eq!(row["rate_micros"], json!(1_085_000_i64));
    assert_eq!(row["version"], json!(1));
    let push_request = api
        .calls
        .iter()
        .find_map(|call| match call {
            Call::Push(request) => Some(request.clone()),
            _ => None,
        })
        .expect("the create must be pushed");
    assert_eq!(push_request.mutations.len(), 1);
    let mutation = &push_request.mutations[0];
    assert_eq!(mutation.entity, "fx_rate");
    assert_eq!(mutation.entity_id, entity_id);
    assert_eq!(mutation.op, "create");
    assert_eq!(
        mutation.payload,
        json!({
            "from_currency": "EUR",
            "to_currency": "USD",
            "rate_date": "2026-12-01",
            "rate_micros": 1_085_000_i64
        })
    );

    let updated = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Update,
            entity_id: entity_id.to_string(),
            payload: json!({ "rate_micros": 1_090_000_i64 }),
        })
        .expect("update fx rate");
    api.pushes
        .push_back(Ok(applied_response(&updated.mutation_id, entity_id, 2)));
    api.pulls.push_back(Ok(PullResponse {
        changes: vec![PullChange {
            seq: 2,
            entity: "fx_rate".to_string(),
            entity_id: entity_id.to_string(),
            op: "update".to_string(),
            version: 2,
            payload: fx_rate_payload_for(entity_id, 2, 1_100_000),
            deleted_at: None,
        }],
        next_seq: 2,
        has_more: false,
    }));
    let summary = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("the update sync must finish");
    assert_eq!(summary.pushed, 1);
    assert_eq!(summary.pulled, 1);
    let row = store
        .entity_json(entity, entity_id)
        .expect("read")
        .expect("the fx rate must exist");
    assert_eq!(
        row["rate_micros"],
        json!(1_100_000_i64),
        "the server payload at the pushed version wins"
    );
    assert_eq!(row["version"], json!(2));

    let deleted = store
        .apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Delete,
            entity_id: entity_id.to_string(),
            payload: json!({}),
        })
        .expect("delete fx rate");
    api.pushes
        .push_back(Ok(applied_response(&deleted.mutation_id, entity_id, 3)));
    let mut deleted_payload = fx_rate_payload_for(entity_id, 3, 1_100_000);
    deleted_payload["deleted_at"] = json!("2026-12-10T00:00:00.000Z");
    api.pulls.push_back(Ok(PullResponse {
        changes: vec![PullChange {
            seq: 3,
            entity: "fx_rate".to_string(),
            entity_id: entity_id.to_string(),
            op: "delete".to_string(),
            version: 3,
            payload: deleted_payload,
            deleted_at: Some("2026-12-10T00:00:00.000Z".to_string()),
        }],
        next_seq: 3,
        has_more: false,
    }));
    let summary = SyncRunner::new(&mut api, &mut store)
        .run()
        .expect("the delete sync must finish");
    assert_eq!(summary.pushed, 1);
    assert_eq!(summary.pulled, 1);
    assert_eq!(store.pending_count().expect("pending"), 0);
    assert_eq!(store.count_active(entity).expect("active"), 0);
    let tombstone = store
        .entity_json(entity, entity_id)
        .expect("read")
        .expect("the tombstone must stay");
    assert_eq!(tombstone["deleted_at"], json!("2026-12-10T00:00:00.000Z"));
    assert_eq!(tombstone["version"], json!(3));
    let pushed_delete = api
        .calls
        .iter()
        .filter_map(|call| match call {
            Call::Push(request) => Some(request.clone()),
            _ => None,
        })
        .flat_map(|request| request.mutations)
        .find(|mutation| mutation.op == "delete")
        .expect("the delete must be pushed");
    assert_eq!(pushed_delete.entity, "fx_rate");
    assert_eq!(pushed_delete.base_version, 2);
}
