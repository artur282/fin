//! Versioned DDL for the local mirror.
//!
//! Every migration is applied once, in order, inside its own transaction and
//! recorded in `schema_migrations`. Tables are `STRICT`, so SQLite rejects a
//! value whose type does not match the column and a mirror cannot silently
//! drift into text money or blob dates.

pub(crate) struct Migration {
    pub(crate) version: u32,
    pub(crate) sql: &'static str,
}

pub(crate) const MIGRATIONS: &[Migration] = &[
    Migration {
        version: 1,
        sql: MIGRATION_1,
    },
    Migration {
        version: 2,
        sql: MIGRATION_2,
    },
    Migration {
        version: 3,
        sql: MIGRATION_3,
    },
    Migration {
        version: 4,
        sql: MIGRATION_4,
    },
    Migration {
        version: 5,
        sql: MIGRATION_5,
    },
    Migration {
        version: 6,
        sql: MIGRATION_6,
    },
    Migration {
        version: 7,
        sql: MIGRATION_7,
    },
];

const MIGRATION_1: &str = r#"
CREATE TABLE accounts (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    type TEXT NOT NULL,
    currency TEXT NOT NULL CHECK (length(currency) = 3),
    institution TEXT,
    opening_balance_minor INTEGER NOT NULL DEFAULT 0,
    archived_at TEXT,
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

CREATE INDEX ix_accounts_deleted_at ON accounts(deleted_at);
CREATE INDEX ix_accounts_name ON accounts(name, id);

CREATE TABLE categories (
    id TEXT PRIMARY KEY NOT NULL,
    parent_id TEXT REFERENCES categories(id) ON DELETE SET NULL,
    name TEXT NOT NULL,
    kind TEXT NOT NULL DEFAULT 'expense'
        CHECK (kind IN ('income', 'expense', 'transfer')),
    color TEXT,
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

CREATE INDEX ix_categories_parent_id ON categories(parent_id);
CREATE INDEX ix_categories_deleted_at ON categories(deleted_at);

CREATE TABLE transactions (
    id TEXT PRIMARY KEY NOT NULL,
    account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    date TEXT NOT NULL,
    amount_minor INTEGER NOT NULL CHECK (amount_minor <> 0),
    currency TEXT NOT NULL CHECK (length(currency) = 3),
    counterparty TEXT,
    description TEXT,
    category_id TEXT REFERENCES categories(id) ON DELETE SET NULL,
    notes TEXT,
    source TEXT NOT NULL DEFAULT 'manual',
    external_id TEXT,
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

CREATE INDEX ix_transactions_deleted_at
    ON transactions(deleted_at, date DESC, id);
CREATE INDEX ix_transactions_account_id
    ON transactions(account_id, date DESC, id);
CREATE INDEX ix_transactions_category_id
    ON transactions(category_id, date DESC, id);
CREATE UNIQUE INDEX ux_transactions_external_id
    ON transactions(account_id, external_id)
    WHERE external_id IS NOT NULL AND deleted_at IS NULL;

CREATE TABLE subscriptions (
    id TEXT PRIMARY KEY NOT NULL,
    merchant TEXT NOT NULL,
    amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
    currency TEXT NOT NULL CHECK (length(currency) = 3),
    cadence TEXT NOT NULL DEFAULT 'monthly'
        CHECK (cadence IN ('weekly', 'monthly', 'quarterly', 'yearly')),
    next_renewal TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'detected'
        CHECK (status IN ('detected', 'confirmed', 'ignored', 'cancelled')),
    confidence INTEGER NOT NULL DEFAULT 50
        CHECK (confidence >= 0 AND confidence <= 100),
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

CREATE INDEX ix_subscriptions_deleted_at
    ON subscriptions(deleted_at, next_renewal, id);

CREATE TABLE budgets (
    id TEXT PRIMARY KEY NOT NULL,
    category_id TEXT REFERENCES categories(id) ON DELETE SET NULL,
    period TEXT NOT NULL DEFAULT 'month'
        CHECK (period IN ('month', 'quarter', 'year')),
    amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
    currency TEXT NOT NULL CHECK (length(currency) = 3),
    rollover INTEGER NOT NULL DEFAULT 0 CHECK (rollover IN (0, 1)),
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

CREATE INDEX ix_budgets_deleted_at ON budgets(deleted_at, period, id);

CREATE TABLE goals (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    target_minor INTEGER NOT NULL CHECK (target_minor > 0),
    currency TEXT NOT NULL CHECK (length(currency) = 3),
    target_date TEXT NOT NULL,
    account_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

CREATE INDEX ix_goals_deleted_at ON goals(deleted_at, target_date, id);

CREATE TABLE outbox_mutations (
    mutation_id TEXT PRIMARY KEY NOT NULL,
    entity TEXT NOT NULL
        CHECK (entity IN ('account', 'category', 'transaction',
                          'subscription', 'budget', 'goal')),
    entity_id TEXT NOT NULL,
    op TEXT NOT NULL CHECK (op IN ('create', 'update', 'delete')),
    base_version INTEGER NOT NULL CHECK (base_version >= 0),
    payload TEXT NOT NULL CHECK (json_valid(payload)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (entity, entity_id)
) STRICT;

CREATE INDEX ix_outbox_mutations_created
    ON outbox_mutations(created_at, mutation_id);
CREATE INDEX ix_outbox_mutations_entity_id ON outbox_mutations(entity_id);

CREATE TABLE sync_state (
    id INTEGER PRIMARY KEY NOT NULL CHECK (id = 1),
    last_seq INTEGER NOT NULL DEFAULT 0 CHECK (last_seq >= 0),
    updated_at TEXT NOT NULL
) STRICT;

INSERT INTO sync_state (id, last_seq, updated_at)
VALUES (1, 0, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'));
"#;

const MIGRATION_2: &str = r#"
CREATE TABLE conflicts (
    mutation_id TEXT PRIMARY KEY NOT NULL,
    entity TEXT NOT NULL
        CHECK (entity IN ('account', 'category', 'transaction',
                          'subscription', 'budget', 'goal')),
    entity_id TEXT NOT NULL,
    op TEXT NOT NULL CHECK (op IN ('create', 'update', 'delete')),
    base_version INTEGER NOT NULL CHECK (base_version >= 0),
    server_version INTEGER CHECK (server_version IS NULL OR server_version >= 1),
    server_payload TEXT CHECK (server_payload IS NULL OR json_valid(server_payload)),
    reason TEXT NOT NULL,
    created_at TEXT NOT NULL,
    resolved_at TEXT
) STRICT;

CREATE INDEX ix_conflicts_pending ON conflicts(resolved_at, created_at);
CREATE INDEX ix_conflicts_entity_id ON conflicts(entity, entity_id);

ALTER TABLE sync_state ADD COLUMN bootstrapped_at TEXT;
"#;

/// The single device profile: local mode or a connected server.
///
/// The row is inserted by the app, never by a migration: a fresh install has no
/// profile until the user chooses *Use on this device* or connects a server,
/// and an install that finished a bootstrap without a profile is resolved to a
/// server profile by the store.
const MIGRATION_3: &str = r#"
CREATE TABLE profile (
    id INTEGER PRIMARY KEY NOT NULL CHECK (id = 1),
    mode TEXT NOT NULL CHECK (mode IN ('local', 'server')),
    profile_id TEXT NOT NULL,
    base_currency TEXT NOT NULL CHECK (length(base_currency) = 3),
    created_at TEXT NOT NULL
) STRICT;
"#;

/// FX rates plus the rebuilt entity checks that accept `fx_rate`.
///
/// SQLite cannot alter a CHECK constraint in place, so the outbox and conflict
/// tables are rebuilt with the widened entity list while copying every row.
/// Their indexes are dropped with the old tables and recreated after the
/// rename, so existing queued mutations and conflicts survive the upgrade.
const MIGRATION_4: &str = r#"
CREATE TABLE fx_rates (
    id TEXT PRIMARY KEY NOT NULL,
    from_currency TEXT NOT NULL
        CHECK (length(from_currency) = 3
               AND from_currency GLOB '[A-Z][A-Z][A-Z]'),
    to_currency TEXT NOT NULL
        CHECK (length(to_currency) = 3
               AND to_currency GLOB '[A-Z][A-Z][A-Z]'),
    rate_date TEXT NOT NULL
        CHECK (length(rate_date) = 10
               AND rate_date GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]'),
    rate_micros INTEGER NOT NULL CHECK (rate_micros > 0),
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT,
    CHECK (from_currency <> to_currency)
) STRICT;

CREATE INDEX ix_fx_rates_deleted_at
    ON fx_rates(deleted_at, rate_date, id);
CREATE UNIQUE INDEX ux_fx_rates_pair_date
    ON fx_rates(from_currency, to_currency, rate_date)
    WHERE deleted_at IS NULL;

CREATE TABLE outbox_mutations_new (
    mutation_id TEXT PRIMARY KEY NOT NULL,
    entity TEXT NOT NULL
        CHECK (entity IN ('account', 'category', 'transaction',
                          'subscription', 'budget', 'goal', 'fx_rate')),
    entity_id TEXT NOT NULL,
    op TEXT NOT NULL CHECK (op IN ('create', 'update', 'delete')),
    base_version INTEGER NOT NULL CHECK (base_version >= 0),
    payload TEXT NOT NULL CHECK (json_valid(payload)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (entity, entity_id)
) STRICT;

INSERT INTO outbox_mutations_new
    (mutation_id, entity, entity_id, op, base_version, payload,
     created_at, updated_at)
SELECT mutation_id, entity, entity_id, op, base_version, payload,
       created_at, updated_at
FROM outbox_mutations;

DROP TABLE outbox_mutations;
ALTER TABLE outbox_mutations_new RENAME TO outbox_mutations;

CREATE INDEX ix_outbox_mutations_created
    ON outbox_mutations(created_at, mutation_id);
CREATE INDEX ix_outbox_mutations_entity_id ON outbox_mutations(entity_id);

CREATE TABLE conflicts_new (
    mutation_id TEXT PRIMARY KEY NOT NULL,
    entity TEXT NOT NULL
        CHECK (entity IN ('account', 'category', 'transaction',
                          'subscription', 'budget', 'goal', 'fx_rate')),
    entity_id TEXT NOT NULL,
    op TEXT NOT NULL CHECK (op IN ('create', 'update', 'delete')),
    base_version INTEGER NOT NULL CHECK (base_version >= 0),
    server_version INTEGER CHECK (server_version IS NULL OR server_version >= 1),
    server_payload TEXT CHECK (server_payload IS NULL OR json_valid(server_payload)),
    reason TEXT NOT NULL,
    created_at TEXT NOT NULL,
    resolved_at TEXT
) STRICT;

INSERT INTO conflicts_new
    (mutation_id, entity, entity_id, op, base_version, server_version,
     server_payload, reason, created_at, resolved_at)
SELECT mutation_id, entity, entity_id, op, base_version, server_version,
       server_payload, reason, created_at, resolved_at
FROM conflicts;

DROP TABLE conflicts;
ALTER TABLE conflicts_new RENAME TO conflicts;

CREATE INDEX ix_conflicts_pending ON conflicts(resolved_at, created_at);
CREATE INDEX ix_conflicts_entity_id ON conflicts(entity, entity_id);
"#;

/// The source label of an FX rate (`manual`, `open.er-api.com`, ...), matching
/// the server model. Existing rows keep the manual default.
const MIGRATION_5: &str = r#"
ALTER TABLE fx_rates ADD COLUMN source TEXT NOT NULL DEFAULT 'manual';
"#;

/// The current API contract the mirror follows: wide currency codes (3-10
/// uppercase alphanumeric), category buckets, transfer ids on transactions,
/// weekly budgets and goal priority.
///
/// SQLite cannot alter a CHECK constraint in place, so the tables carrying one
/// are rebuilt with the widened rules while copying every row. The caller
/// disables foreign keys around this migration (the documented table-rebuild
/// procedure) and re-enables them afterwards. The `categories` table takes the
/// new column with a plain `ALTER TABLE` because it carries no currency check.
const MIGRATION_6: &str = r#"
CREATE TABLE profile_new (
    id INTEGER PRIMARY KEY NOT NULL CHECK (id = 1),
    mode TEXT NOT NULL CHECK (mode IN ('local', 'server')),
    profile_id TEXT NOT NULL,
    base_currency TEXT NOT NULL
        CHECK (length(base_currency) BETWEEN 3 AND 10
               AND base_currency NOT GLOB '*[^A-Z0-9]*'),
    created_at TEXT NOT NULL
) STRICT;

INSERT INTO profile_new (id, mode, profile_id, base_currency, created_at)
SELECT id, mode, profile_id, base_currency, created_at FROM profile;

DROP TABLE profile;
ALTER TABLE profile_new RENAME TO profile;

CREATE TABLE accounts_new (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    type TEXT NOT NULL,
    currency TEXT NOT NULL
        CHECK (length(currency) BETWEEN 3 AND 10
               AND currency NOT GLOB '*[^A-Z0-9]*'),
    institution TEXT,
    opening_balance_minor INTEGER NOT NULL DEFAULT 0,
    archived_at TEXT,
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

INSERT INTO accounts_new
    (id, name, type, currency, institution, opening_balance_minor,
     archived_at, version, created_at, updated_at, deleted_at)
SELECT id, name, type, currency, institution, opening_balance_minor,
       archived_at, version, created_at, updated_at, deleted_at
FROM accounts;

DROP TABLE accounts;
ALTER TABLE accounts_new RENAME TO accounts;

CREATE INDEX ix_accounts_deleted_at ON accounts(deleted_at);
CREATE INDEX ix_accounts_name ON accounts(name, id);

ALTER TABLE categories ADD COLUMN bucket TEXT
    CHECK (bucket IS NULL OR bucket IN ('needs', 'wants', 'savings'));

CREATE TABLE transactions_new (
    id TEXT PRIMARY KEY NOT NULL,
    account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    date TEXT NOT NULL,
    amount_minor INTEGER NOT NULL CHECK (amount_minor <> 0),
    currency TEXT NOT NULL
        CHECK (length(currency) BETWEEN 3 AND 10
               AND currency NOT GLOB '*[^A-Z0-9]*'),
    counterparty TEXT,
    description TEXT,
    category_id TEXT REFERENCES categories(id) ON DELETE SET NULL,
    notes TEXT,
    source TEXT NOT NULL DEFAULT 'manual',
    external_id TEXT,
    transfer_id TEXT,
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

INSERT INTO transactions_new
    (id, account_id, date, amount_minor, currency, counterparty, description,
     category_id, notes, source, external_id, transfer_id, version, created_at,
     updated_at, deleted_at)
SELECT id, account_id, date, amount_minor, currency, counterparty, description,
       category_id, notes, source, external_id, NULL, version, created_at,
       updated_at, deleted_at
FROM transactions;

DROP TABLE transactions;
ALTER TABLE transactions_new RENAME TO transactions;

CREATE INDEX ix_transactions_deleted_at
    ON transactions(deleted_at, date DESC, id);
CREATE INDEX ix_transactions_account_id
    ON transactions(account_id, date DESC, id);
CREATE INDEX ix_transactions_category_id
    ON transactions(category_id, date DESC, id);
CREATE INDEX ix_transactions_transfer_id
    ON transactions(transfer_id) WHERE transfer_id IS NOT NULL;
CREATE UNIQUE INDEX ux_transactions_external_id
    ON transactions(account_id, external_id)
    WHERE external_id IS NOT NULL AND deleted_at IS NULL;

CREATE TABLE subscriptions_new (
    id TEXT PRIMARY KEY NOT NULL,
    merchant TEXT NOT NULL,
    amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
    currency TEXT NOT NULL
        CHECK (length(currency) BETWEEN 3 AND 10
               AND currency NOT GLOB '*[^A-Z0-9]*'),
    cadence TEXT NOT NULL DEFAULT 'monthly'
        CHECK (cadence IN ('weekly', 'monthly', 'quarterly', 'yearly')),
    next_renewal TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'detected'
        CHECK (status IN ('detected', 'confirmed', 'ignored', 'cancelled')),
    confidence INTEGER NOT NULL DEFAULT 50
        CHECK (confidence >= 0 AND confidence <= 100),
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

INSERT INTO subscriptions_new
    (id, merchant, amount_minor, currency, cadence, next_renewal, status,
     confidence, version, created_at, updated_at, deleted_at)
SELECT id, merchant, amount_minor, currency, cadence, next_renewal, status,
       confidence, version, created_at, updated_at, deleted_at
FROM subscriptions;

DROP TABLE subscriptions;
ALTER TABLE subscriptions_new RENAME TO subscriptions;

CREATE INDEX ix_subscriptions_deleted_at
    ON subscriptions(deleted_at, next_renewal, id);

CREATE TABLE budgets_new (
    id TEXT PRIMARY KEY NOT NULL,
    category_id TEXT REFERENCES categories(id) ON DELETE SET NULL,
    period TEXT NOT NULL DEFAULT 'month'
        CHECK (period IN ('week', 'month', 'quarter', 'year')),
    amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
    currency TEXT NOT NULL
        CHECK (length(currency) BETWEEN 3 AND 10
               AND currency NOT GLOB '*[^A-Z0-9]*'),
    rollover INTEGER NOT NULL DEFAULT 0 CHECK (rollover IN (0, 1)),
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

INSERT INTO budgets_new
    (id, category_id, period, amount_minor, currency, rollover, version,
     created_at, updated_at, deleted_at)
SELECT id, category_id, period, amount_minor, currency, rollover, version,
       created_at, updated_at, deleted_at
FROM budgets;

DROP TABLE budgets;
ALTER TABLE budgets_new RENAME TO budgets;

CREATE INDEX ix_budgets_deleted_at ON budgets(deleted_at, period, id);

CREATE TABLE goals_new (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    target_minor INTEGER NOT NULL CHECK (target_minor > 0),
    currency TEXT NOT NULL
        CHECK (length(currency) BETWEEN 3 AND 10
               AND currency NOT GLOB '*[^A-Z0-9]*'),
    target_date TEXT NOT NULL,
    account_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
    priority INTEGER NOT NULL DEFAULT 100 CHECK (priority >= 0),
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT
) STRICT;

INSERT INTO goals_new
    (id, name, target_minor, currency, target_date, account_id, priority,
     version, created_at, updated_at, deleted_at)
SELECT id, name, target_minor, currency, target_date, account_id, 100,
       version, created_at, updated_at, deleted_at
FROM goals;

DROP TABLE goals;
ALTER TABLE goals_new RENAME TO goals;

CREATE INDEX ix_goals_deleted_at ON goals(deleted_at, target_date, id);

CREATE TABLE fx_rates_new (
    id TEXT PRIMARY KEY NOT NULL,
    from_currency TEXT NOT NULL
        CHECK (length(from_currency) BETWEEN 3 AND 10
               AND from_currency NOT GLOB '*[^A-Z0-9]*'),
    to_currency TEXT NOT NULL
        CHECK (length(to_currency) BETWEEN 3 AND 10
               AND to_currency NOT GLOB '*[^A-Z0-9]*'),
    rate_date TEXT NOT NULL
        CHECK (length(rate_date) = 10
               AND rate_date GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]'),
    rate_micros INTEGER NOT NULL CHECK (rate_micros > 0),
    source TEXT NOT NULL DEFAULT 'manual',
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT,
    updated_at TEXT,
    deleted_at TEXT,
    CHECK (from_currency <> to_currency)
) STRICT;

INSERT INTO fx_rates_new
    (id, from_currency, to_currency, rate_date, rate_micros, source, version,
     created_at, updated_at, deleted_at)
SELECT id, from_currency, to_currency, rate_date, rate_micros, source, version,
       created_at, updated_at, deleted_at
FROM fx_rates;

DROP TABLE fx_rates;
ALTER TABLE fx_rates_new RENAME TO fx_rates;

CREATE INDEX ix_fx_rates_deleted_at
    ON fx_rates(deleted_at, rate_date, id);
CREATE UNIQUE INDEX ux_fx_rates_pair_date
    ON fx_rates(from_currency, to_currency, rate_date)
    WHERE deleted_at IS NULL;
"#;

/// Subscription direction (`expense` default, or `income`), matching the API.
///
/// The column is added in place: every existing subscription keeps its row and
/// defaults to `expense`, and the CHECK rejects any other value on new writes.
const MIGRATION_7: &str = r#"
ALTER TABLE subscriptions ADD COLUMN direction TEXT NOT NULL DEFAULT 'expense'
    CHECK (direction IN ('expense', 'income'));
"#;
