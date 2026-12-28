//! The single device profile: local mode or a connected server.
//!
//! A fresh install has no profile row until the user picks a mode, and that
//! absence is what drives the first-run welcome. Once a row exists it never
//! changes identity: connecting a server flips the mode and keeps the profile
//! id and base currency.
//!
//! A local profile is a device-only ledger: it has no token and never calls
//! the API. It is created by `LocalStore::init_local_profile`, which seeds a
//! usable starter ledger exactly once, through the same optimistic write path
//! (mirror row plus outbox mutation) every other local create uses.
//!
//! An install that bootstrapped from a server before this build had a profile
//! row is a server profile: `LocalStore::profile` resolves that case lazily,
//! so an existing install keeps its server session flow instead of being
//! mistaken for a first run.

use std::str::FromStr;

use rusqlite::{params, Connection, OptionalExtension};
use serde_json::json;
use uuid::Uuid;

use super::bootstrap::{replace_snapshot_in, BootstrapSnapshot};
use super::write::write_in;
use super::{now_iso, Entity, LocalStore, MutationOp, Result, StoreError};

/// The base currency a new local profile starts with.
pub const DEFAULT_BASE_CURRENCY: &str = "EUR";

/// The account a local seed creates.
const SEED_ACCOUNT: (&str, &str) = ("Cash", "cash");

/// The categories a local seed creates, in creation order.
const SEED_CATEGORIES: [(&str, &str); 7] = [
    ("Salary", "income"),
    ("Rent", "expense"),
    ("Groceries", "expense"),
    ("Transport", "expense"),
    ("Utilities", "expense"),
    ("Entertainment", "expense"),
    ("Transfer", "transfer"),
];

/// How the device profile is backed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProfileMode {
    /// A device-only ledger served from the local store.
    Local,
    /// A server account reached over HTTP, with the mirror as its offline copy.
    Server,
}

impl ProfileMode {
    /// The name the webview reads.
    pub fn as_str(self) -> &'static str {
        match self {
            ProfileMode::Local => "local",
            ProfileMode::Server => "server",
        }
    }
}

impl FromStr for ProfileMode {
    type Err = StoreError;

    fn from_str(value: &str) -> Result<Self> {
        match value {
            "local" => Ok(ProfileMode::Local),
            "server" => Ok(ProfileMode::Server),
            other => Err(StoreError::InvalidPayload(format!(
                "unknown profile mode: {other}"
            ))),
        }
    }
}

/// The device profile row.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Profile {
    pub mode: ProfileMode,
    /// Stable identity of the ledger on this device.
    pub profile_id: String,
    pub base_currency: String,
    pub created_at: String,
}

impl LocalStore {
    /// Reads the device profile, or `None` on a first run.
    ///
    /// An install that completed a bootstrap without a profile row predates the
    /// profile: it is a server profile, so the row is written once and every
    /// later read returns the same identity.
    pub fn profile(&self) -> Result<Option<Profile>> {
        if let Some(profile) = profile_in(self.connection())? {
            return Ok(Some(profile));
        }
        if !self.bootstrap_done()? {
            return Ok(None);
        }
        let now = now_iso(self.connection())?;
        insert_profile_in(
            self.connection(),
            ProfileMode::Server,
            &new_profile_id(),
            DEFAULT_BASE_CURRENCY,
            &now,
        )?;
        profile_in(self.connection())
    }

    /// Creates the local profile and seeds the starter ledger exactly once.
    ///
    /// A store that already has a profile is a no-op: the existing profile comes
    /// back unchanged and nothing is written. Without a profile, the ledger is
    /// seeded only while all seven tables are empty, so an existing ledger is
    /// never duplicated and a second init never re-seeds.
    pub fn init_local_profile(&mut self, base_currency: &str) -> Result<Profile> {
        let base_currency = normalize_currency(base_currency)?;
        let transaction = self.connection_mut().transaction()?;
        if let Some(profile) = profile_in(&transaction)? {
            return Ok(profile);
        }

        let now = now_iso(&transaction)?;
        let profile = Profile {
            mode: ProfileMode::Local,
            profile_id: new_profile_id(),
            base_currency: base_currency.clone(),
            created_at: now.clone(),
        };
        insert_profile_in(
            &transaction,
            profile.mode,
            &profile.profile_id,
            &profile.base_currency,
            &profile.created_at,
        )?;
        if ledger_is_empty(&transaction)? {
            seed_ledger(&transaction, &base_currency, &now)?;
        }
        transaction.commit()?;
        Ok(profile)
    }

    /// Stores a new base currency on the existing profile.
    ///
    /// Nothing is converted: local reports filter by the base currency, exactly
    /// like the server's v1 rule. The untouched seeded account follows the new
    /// base currency so picking USD during onboarding does not leave the
    /// starter Cash account in EUR.
    pub fn set_base_currency(&mut self, base_currency: &str) -> Result<Profile> {
        let base_currency = normalize_currency(base_currency)?;
        let transaction = self.connection_mut().transaction()?;
        let previous = profile_in(&transaction)?.ok_or(StoreError::NoProfile)?;
        let now = now_iso(&transaction)?;
        let updated = transaction.execute(
            "UPDATE profile SET base_currency = ?1 WHERE id = 1",
            [&base_currency],
        )?;
        if updated == 0 {
            return Err(StoreError::NoProfile);
        }
        if previous.mode == ProfileMode::Local && previous.base_currency != base_currency {
            sync_seeded_account_currency(
                &transaction,
                &previous.base_currency,
                &base_currency,
                &now,
            )?;
        }
        let profile = profile_in(&transaction)?.ok_or(StoreError::NoProfile)?;
        transaction.commit()?;
        Ok(profile)
    }

    /// Replaces every local row with a server snapshot and turns the profile
    /// into a server profile.
    ///
    /// The caller has already confirmed the local data may be discarded. One
    /// transaction covers the outbox, the conflicts, the mirror, the cursor and
    /// the profile, so a snapshot the mirror rejects leaves the local ledger
    /// exactly as it was.
    pub fn adopt_server_snapshot(&mut self, snapshot: &BootstrapSnapshot) -> Result<Profile> {
        let transaction = self.connection_mut().transaction()?;
        transaction.execute_batch(
            "DELETE FROM transactions;
             DELETE FROM subscriptions;
             DELETE FROM budgets;
             DELETE FROM goals;
             DELETE FROM fx_rates;
             DELETE FROM accounts;
             DELETE FROM categories;
             DELETE FROM outbox_mutations;
             DELETE FROM conflicts;",
        )?;
        let now = now_iso(&transaction)?;
        transaction.execute(
            "UPDATE sync_state
             SET last_seq = 0, bootstrapped_at = NULL, updated_at = ?1
             WHERE id = 1",
            [&now],
        )?;

        let profile = match profile_in(&transaction)? {
            Some(profile) => profile,
            None => {
                let profile = Profile {
                    mode: ProfileMode::Server,
                    profile_id: new_profile_id(),
                    base_currency: DEFAULT_BASE_CURRENCY.to_string(),
                    created_at: now,
                };
                insert_profile_in(
                    &transaction,
                    profile.mode,
                    &profile.profile_id,
                    &profile.base_currency,
                    &profile.created_at,
                )?;
                profile
            }
        };
        replace_snapshot_in(&transaction, snapshot)?;
        transaction.execute("UPDATE profile SET mode = 'server' WHERE id = 1", [])?;
        transaction.commit()?;
        Ok(Profile {
            mode: ProfileMode::Server,
            ..profile
        })
    }
}

fn new_profile_id() -> String {
    Uuid::now_v7().to_string()
}

/// Trims and uppercases a currency, rejecting anything that is not ISO-shaped.
fn normalize_currency(value: &str) -> Result<String> {
    let normalized = value.trim().to_ascii_uppercase();
    if !(3..=10).contains(&normalized.len())
        || !normalized
            .bytes()
            .all(|byte| byte.is_ascii_uppercase() || byte.is_ascii_digit())
    {
        return Err(StoreError::InvalidPayload(
            "currency must be a 3-10 character uppercase code".to_string(),
        ));
    }
    Ok(normalized)
}

fn insert_profile_in(
    conn: &Connection,
    mode: ProfileMode,
    profile_id: &str,
    base_currency: &str,
    created_at: &str,
) -> Result<()> {
    conn.execute(
        "INSERT INTO profile (id, mode, profile_id, base_currency, created_at)
         VALUES (1, ?1, ?2, ?3, ?4)
         ON CONFLICT(id) DO NOTHING",
        params![mode.as_str(), profile_id, base_currency, created_at],
    )?;
    Ok(())
}

pub(crate) fn profile_in(conn: &Connection) -> Result<Option<Profile>> {
    let raw: Option<(String, String, String, String)> = conn
        .query_row(
            "SELECT mode, profile_id, base_currency, created_at FROM profile WHERE id = 1",
            [],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
        )
        .optional()?;
    raw.map(|(mode, profile_id, base_currency, created_at)| {
        Ok(Profile {
            mode: ProfileMode::from_str(&mode)?,
            profile_id,
            base_currency,
            created_at,
        })
    })
    .transpose()
}

/// True when no ledger row exists, tombstones included.
///
/// A tombstone still means the ledger existed: re-seeding it would create a
/// second starter ledger after the user deleted the first one.
fn ledger_is_empty(conn: &Connection) -> Result<bool> {
    let rows: i64 = conn.query_row(
        "SELECT (SELECT COUNT(*) FROM accounts)
              + (SELECT COUNT(*) FROM categories)
              + (SELECT COUNT(*) FROM transactions)
              + (SELECT COUNT(*) FROM subscriptions)
              + (SELECT COUNT(*) FROM budgets)
              + (SELECT COUNT(*) FROM goals)
              + (SELECT COUNT(*) FROM fx_rates)",
        [],
        |row| row.get(0),
    )?;
    Ok(rows == 0)
}

/// Keeps the untouched seeded account in the new base currency.
///
/// Only the starter ledger qualifies: a single active account that is still
/// the seeded Cash account (name, type, zero opening balance and the previous
/// base currency) with no transactions. Any other ledger keeps its accounts
/// exactly as they are.
fn sync_seeded_account_currency(
    conn: &Connection,
    previous: &str,
    next: &str,
    now: &str,
) -> Result<()> {
    let mut statement = conn.prepare(
        "SELECT id, name, type, currency, opening_balance_minor FROM accounts
         WHERE deleted_at IS NULL",
    )?;
    let accounts: Vec<(String, String, String, String, i64)> = statement
        .query_map([], |row| {
            Ok((
                row.get(0)?,
                row.get(1)?,
                row.get(2)?,
                row.get(3)?,
                row.get(4)?,
            ))
        })?
        .collect::<rusqlite::Result<_>>()?;
    let [(id, name, account_type, currency, opening_balance_minor)] = accounts.as_slice() else {
        return Ok(());
    };
    if name != SEED_ACCOUNT.0
        || account_type != SEED_ACCOUNT.1
        || *opening_balance_minor != 0
        || currency != previous
    {
        return Ok(());
    }
    let transactions: i64 = conn.query_row(
        "SELECT COUNT(*) FROM transactions WHERE account_id = ?1",
        [id],
        |row| row.get(0),
    )?;
    if transactions > 0 {
        return Ok(());
    }
    write_in(
        conn,
        Entity::Account,
        MutationOp::Update,
        id,
        &json!({ "currency": next }),
        now,
    )?;
    Ok(())
}

/// Writes the starter account and categories through the normal local write.
fn seed_ledger(conn: &Connection, base_currency: &str, now: &str) -> Result<()> {
    let (name, account_type) = SEED_ACCOUNT;
    write_in(
        conn,
        Entity::Account,
        MutationOp::Create,
        &new_profile_id(),
        &json!({
            "name": name,
            "type": account_type,
            "currency": base_currency,
            "institution": null,
            "opening_balance_minor": 0,
            "archived_at": null,
        }),
        now,
    )?;
    for (name, kind) in SEED_CATEGORIES {
        write_in(
            conn,
            Entity::Category,
            MutationOp::Create,
            &new_profile_id(),
            &json!({
                "parent_id": null,
                "name": name,
                "kind": kind,
                "color": null,
            }),
            now,
        )?;
    }
    Ok(())
}
