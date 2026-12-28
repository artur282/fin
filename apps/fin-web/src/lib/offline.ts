/**
 * Offline-first request layer.
 *
 * The desktop shell keeps a native SQLite mirror of the six synced entities and
 * an outbox of pending writes. This module serves the same `/v1/...` requests
 * from that mirror, but only when BOTH conditions hold:
 *
 * 1. `navigator.onLine === false`, and
 * 2. the Tauri bridge exists (`window.__TAURI__`).
 *
 * In a browser, or in the desktop shell while online, the request layer keeps
 * its HTTP behavior unchanged: `offlineActive()` is the only check the client
 * adds to the online path.
 *
 * Reads return the mirror rows in the shapes and order the API serializers
 * produce (see `apps/fin-api/src/fin_api/schemas.py`): the mirror-managed
 * `deleted_at` column is dropped, a budget `rollover` integer becomes a
 * boolean, and a goal carries the `progress_minor` field the API always sends
 * (the mirror cannot compute account balances, so it reports 0).
 *
 * Writes apply optimistically through the native commands and read the written
 * row back with `local_get`, so the caller always receives the row that is now
 * in the mirror. API-only fields are translated (`archived` ->
 * `archived_at`); anything else the offline path cannot represent is rejected
 * with a message that names the field or the feature instead of silently
 * dropping it.
 */

import {
  nativeAvailable,
  nativeCreate,
  nativeDelete,
  nativeErrorMessage,
  nativeGet,
  nativeList,
  nativeProfile,
  nativeStatus,
  nativeUpdate,
  type NativeProfile,
  type NativeStatus,
} from "./native";
import { handleLocalAiRequest } from "./local-ai";
import {
  isReportMonth,
  localAccountBalances,
  localBudgetStatus,
  localMonthlyReport,
  normalizeLocalCurrency,
  type LocalLedgerRows,
} from "./local-ledger";
import { currentMonthIso } from "./reports";
import type {
  Account,
  Budget,
  Category,
  FxRate,
  Goal,
  Subscription,
  Transaction,
  TransactionPage,
} from "./types";

/** The part of the client's request options this layer reads. */
export interface OfflineRequestInit {
  method?: string;
  body?: unknown;
}

/** A request that cannot be served from the local mirror. */
export class OfflineError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "OfflineError";
  }
}

/** Why a request needs the network, in a sentence the UI can show as is. */
const ONLINE_SUFFIX = " Connect to the internet and try again.";

/** A mirror that was never bootstrapped cannot answer a read or accept a write. */
export const MIRROR_UNSYNCED_MESSAGE =
  "The local mirror has not been synced yet. Go online and sync once before using Fin offline.";

type Row = Record<string, unknown>;

/** True when a server profile should use the mirror because it is offline. */
export function offlineActive(): boolean {
  if (typeof navigator === "undefined") {
    return false;
  }
  return navigator.onLine === false && nativeAvailable();
}

let localModePromise: Promise<boolean> | null = null;

/**
 * True when the desktop profile is `local`.
 *
 * The native row is read once and cached: the mode changes only when the user
 * chooses a mode or connects a server, and both call {@link resetLocalMode}.
 */
async function localMode(): Promise<boolean> {
  if (!nativeAvailable()) {
    return false;
  }
  localModePromise ??= nativeProfile()
    .then((profile) => profile?.mode === "local")
    .catch(() => false);
  return localModePromise;
}

/** Drops the cached profile mode after it changed. */
export function resetLocalMode(): void {
  localModePromise = null;
}

let localFallback = false;
const fallbackListeners = new Set<() => void>();

/**
 * Turns the runtime fallback on or off.
 *
 * The fallback exists for one case: a native `server` profile whose server
 * session could not be restored. The profile stays a server profile and no
 * mode is written; the app simply reads the mirror saved on this device until
 * a server session comes back. Listeners re-render the notice and the sync bar.
 */
export function setLocalFallback(active: boolean): void {
  if (localFallback === active) {
    return;
  }
  localFallback = active;
  for (const listener of [...fallbackListeners]) {
    listener();
  }
}

/** True while the device copy of a server profile is in use. */
export function localFallbackActive(): boolean {
  return localFallback;
}

/** Subscribes to fallback changes, for `useSyncExternalStore`. */
export function subscribeLocalFallback(listener: () => void): () => void {
  fallbackListeners.add(listener);
  return () => {
    fallbackListeners.delete(listener);
  };
}

/**
 * True when requests must be served from the native mirror.
 *
 * A local profile always reads and writes the mirror, online or offline. A
 * server profile normally keeps the HTTP pipeline and only falls back to the
 * mirror while the browser reports no connection; the explicit server-session
 * fallback opens the mirror regardless, because there is no session to use.
 * In a plain browser this is always false, so its request pipeline is HTTP.
 */
export async function localRequestActive(): Promise<boolean> {
  if (localFallbackActive()) {
    return true;
  }
  if (await localMode()) {
    return true;
  }
  return offlineActive();
}

/**
 * Serves one API request from the mirror, or throws an {@link OfflineError}.
 * The caller checks {@link localRequestActive} first; this function assumes the
 * mirror is the active source.
 */
export async function offlineRequest(
  path: string,
  options: OfflineRequestInit = {},
): Promise<unknown> {
  const { pathname, params } = parseTarget(path);
  const method = (options.method ?? "GET").toUpperCase();
  // A local profile and the server-session fallback both read the device copy;
  // the fallback changes no profile mode, only the runtime data source.
  const local = await localMode();
  const mirror = local || localFallbackActive();

  if (local && (pathname === "/v1/ai" || pathname.startsWith("/v1/ai/"))) {
    const profile = await requireLocalProfile();
    return handleLocalAiRequest({
      pathname,
      method,
      body: options.body,
      profile,
      read: (path, init) => offlineRequest(path, init),
    });
  }

  const feature = onlineOnlyFeature(pathname, mirror);
  if (feature !== null) {
    throw new OfflineError(
      mirror && local
        ? `${feature} is not available in a device-only profile yet.`
        : `${feature} is only available online.${ONLINE_SUFFIX}`,
    );
  }

  // A device copy never waits for a server bootstrap; a server mirror does.
  if (!mirror) {
    await requireSyncedMirror();
  }

  if (method === "GET") {
    if (mirror) {
      const localRead = await readLocalAggregate(pathname, params);
      if (localRead !== NOT_LOCAL) {
        return localRead;
      }
    }
    return readCollection(pathname, params);
  }
  return writeCollection(method, pathname, options.body);
}

interface Target {
  pathname: string;
  params: URLSearchParams;
}

function parseTarget(path: string): Target {
  const index = path.indexOf("?");
  if (index === -1) {
    return { pathname: path, params: new URLSearchParams() };
  }
  return {
    pathname: path.slice(0, index),
    params: new URLSearchParams(path.slice(index + 1)),
  };
}

// --- routing --------------------------------------------------------------

/** The API collection path to the entity name the native commands use. */
const COLLECTIONS: Record<string, string> = {
  accounts: "account",
  categories: "category",
  transactions: "transaction",
  subscriptions: "subscription",
  budgets: "budget",
  goals: "goal",
  "fx-rates": "fx_rate",
};

const PLURALS: Record<string, string> = {
  account: "accounts",
  category: "categories",
  transaction: "transactions",
  subscription: "subscriptions",
  budget: "budgets",
  goal: "goals",
  fx_rate: "fx rates",
};

/**
 * Paths that need the server even in the desktop shell. They are checked before
 * the collection router so a nested path such as `/v1/budgets/status` never
 * looks like a budget id.
 */
const ONLINE_ONLY: ReadonlyArray<{ path: string; feature: string }> = [
  { path: "/v1/auth", feature: "Signing in" },
  { path: "/v1/me", feature: "Account settings" },
  { path: "/v1/devices", feature: "Device management" },
  { path: "/v1/export", feature: "Data export" },
  { path: "/v1/forecast", feature: "Forecasting" },
  { path: "/v1/imports", feature: "Importing" },
  { path: "/v1/ai", feature: "AI assistance" },
  { path: "/v1/subscriptions/detect", feature: "Subscription detection" },
  { path: "/v1/planning", feature: "Planning" },
  { path: "/v1/transfers", feature: "Sending transfers" },
];

/**
 * Paths the server owns, but a local profile computes from its own rows. They
 * stay server-only for the offline mirror of a server profile.
 */
const SERVER_OR_LOCAL: ReadonlyArray<{ path: string; feature: string }> = [
  { path: "/v1/reports", feature: "Reports" },
  { path: "/v1/accounts/balances", feature: "Account balances" },
  { path: "/v1/budgets/status", feature: "Budget status" },
];

function onlineOnlyFeature(pathname: string, mirrorActive: boolean): string | null {
  const entries = mirrorActive ? ONLINE_ONLY : [...ONLINE_ONLY, ...SERVER_OR_LOCAL];
  for (const entry of entries) {
    if (pathname === entry.path || pathname.startsWith(entry.path + "/")) {
      return entry.feature;
    }
  }
  return null;
}

// --- local aggregates ------------------------------------------------------

/** Distinguishes "not an aggregate this layer owns" from a real result. */
const NOT_LOCAL: unique symbol = Symbol("not-local");

async function readLocalAggregate(
  pathname: string,
  params: URLSearchParams,
): Promise<unknown | typeof NOT_LOCAL> {
  switch (pathname) {
    case "/v1/accounts/balances":
      return readLocalBalances(params);
    case "/v1/reports/monthly":
      return readLocalReport(params);
    case "/v1/budgets/status":
      return readLocalBudgetStatus(params);
    case "/v1/budgets/suggestions":
      return readLocalBudgetSuggestions(params);
    default:
      return NOT_LOCAL;
  }
}

async function readLocalBalances(params: URLSearchParams): Promise<unknown> {
  assertParams(params, ["include_archived"]);
  const includeArchived = params.get("include_archived") === "true";
  const accounts = (await mirrorRows("account")).map(accountOut);
  const transactions = (await mirrorRows("transaction")).map(transactionOut);
  return localAccountBalances(
    { fxRates: [], accounts, categories: [], transactions, subscriptions: [], budgets: [] },
    includeArchived,
  );
}

async function readLocalReport(params: URLSearchParams): Promise<unknown> {
  assertParams(params, ["month", "currency"]);
  const profile = await requireLocalProfile();
  const month = readLocalMonth(params.get("month"));
  const currency = readLocalCurrency(params.get("currency"), profile.baseCurrency);
  const ledger = await localLedger();
  return localMonthlyReport(ledger, month, currency);
}

async function readLocalBudgetStatus(params: URLSearchParams): Promise<unknown> {
  assertParams(params, ["month", "period"]);
  const month = readLocalMonth(params.get("month"));
  const period = params.get("period");
  if (period !== null && !["week", "month", "quarter", "year"].includes(period)) {
    throw new OfflineError("period must be week, month, quarter or year");
  }
  const ledger = await localLedger();
  return localBudgetStatus(ledger, month, period);
}

async function readLocalBudgetSuggestions(params: URLSearchParams): Promise<unknown> {
  assertParams(params, ["months"]);
  const months = readIntegerParam("months", params.get("months"), 1, 12) ?? 3;
  const profile = await requireLocalProfile();
  const ledger = await localLedger();
  const currency = normalizeLocalCurrency(profile.baseCurrency);
  const today = todayIso();
  const currentMonth = today.slice(0, 7);
  const start = addMonths(currentMonth, -(months - 1));
  const end = addMonths(currentMonth, 1);
  const categories = new Map(ledger.categories.map((row) => [row.id, row.name]));
  const existing = new Map<string, string>();
  for (const budget of ledger.budgets) {
    if (budget.category_id) {
      existing.set(`${budget.category_id}|${budget.currency}|${budget.period}`, budget.id);
    }
  }
  const totals = new Map<string, { total: number; months: Set<string> }>();
  for (const transaction of ledger.transactions) {
    if (transaction.amount_minor >= 0 || transaction.transfer_id) {
      continue;
    }
    if (normalizeLocalCurrency(transaction.currency) !== currency) {
      continue;
    }
    if (!transaction.category_id || !categories.has(transaction.category_id)) {
      continue;
    }
    const date = transaction.date;
    if (date < start || date >= end) {
      continue;
    }
    const entry = totals.get(transaction.category_id) ?? { total: 0, months: new Set<string>() };
    entry.total += -transaction.amount_minor;
    entry.months.add(date.slice(0, 7));
    totals.set(transaction.category_id, entry);
  }
  const suggestions = [];
  for (const [categoryId, entry] of totals) {
    if (entry.total <= 0) {
      continue;
    }
    const average = Math.floor((entry.total + Math.floor(months / 2)) / months);
    const suggested = Math.max(1, Math.floor((average + 99) / 100) * 100);
    suggestions.push({
      category_id: categoryId,
      category_name: categories.get(categoryId) ?? "",
      currency,
      months_considered: months,
      months_with_spending: entry.months.size,
      average_minor: average,
      suggested_amount_minor: suggested,
      existing_budget_id: existing.get(`${categoryId}|${currency}|month`) ?? null,
    });
  }
  suggestions.sort((left, right) => {
    if (left.average_minor !== right.average_minor) {
      return right.average_minor - left.average_minor;
    }
    return compareText(left.category_name, right.category_name);
  });
  return suggestions;
}

/** Adds or subtracts calendar months from a YYYY-MM month key. */
function addMonths(month: string, delta: number): string {
  const [year, monthNumber] = month.split("-").map(Number);
  const total = (year ?? 0) * 12 + ((monthNumber ?? 1) - 1) + delta;
  const nextYear = Math.floor(total / 12);
  const nextMonth = total - nextYear * 12 + 1;
  return `${String(nextYear).padStart(4, "0")}-${String(nextMonth).padStart(2, "0")}`;
}

async function localLedger(): Promise<LocalLedgerRows> {
  const [accounts, categories, transactions, subscriptions, budgets, fxRates] =
    await Promise.all([
      mirrorRows("account"),
      mirrorRows("category"),
      mirrorRows("transaction"),
      mirrorRows("subscription"),
      mirrorRows("budget"),
      mirrorRows("fx_rate"),
    ]);
  return {
    fxRates: fxRates.map(fxRateOut),
    accounts: accounts.map(accountOut),
    categories: categories.map(categoryOut),
    transactions: transactions.map(transactionOut),
    subscriptions: subscriptions.map(subscriptionOut),
    budgets: budgets.map(budgetOut),
  };
}

async function requireLocalProfile(): Promise<NativeProfile> {
  const profile = await nativeOrThrow(() => nativeProfile());
  if (profile === null) {
    throw new OfflineError("There is no device profile yet. Choose how to use Fin first.");
  }
  return profile;
}

function readLocalMonth(raw: string | null): string {
  const value = raw ?? currentMonthIso();
  if (!isReportMonth(value)) {
    throw new OfflineError("month must use YYYY-MM between 1900-01 and 2100-12");
  }
  return value;
}

function readLocalCurrency(raw: string | null, fallback: string): string {
  try {
    return normalizeLocalCurrency(raw ?? fallback);
  } catch {
    throw new OfflineError("currency must be a 3-10 character uppercase code");
  }
}

function segmentsOf(pathname: string): string[] {
  return pathname.split("/").filter((segment) => segment !== "");
}

function collectionEntity(pathname: string): string | null {
  const segments = segmentsOf(pathname);
  if (segments.length !== 2 || segments[0] !== "v1") {
    return null;
  }
  return COLLECTIONS[segments[1]] ?? null;
}

// --- the mirror itself ----------------------------------------------------

async function requireSyncedMirror(): Promise<void> {
  let status: NativeStatus;
  try {
    status = await nativeStatus();
  } catch (failure) {
    throw new OfflineError(nativeErrorMessage(failure));
  }
  if (!status.bootstrapDone) {
    throw new OfflineError(MIRROR_UNSYNCED_MESSAGE);
  }
}

function isRow(value: unknown): value is Row {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/** The page size the native store accepts for one `local_list` call. */
const MIRROR_PAGE = 500;

/**
 * Every active row of one entity.
 *
 * The native list is paged so a mirror larger than one page is read completely:
 * a full page means there may be more, a short page ends the walk. Each call
 * carries at most [`MIRROR_PAGE`] rows, so the payload of one command stays
 * bounded while the caller's result is the whole collection.
 */
async function mirrorRows(entity: string): Promise<Row[]> {
  const rows: Row[] = [];
  for (let offset = 0; ; offset += MIRROR_PAGE) {
    const page = await nativeOrThrow(() => nativeList(entity, MIRROR_PAGE, offset));
    rows.push(...page.filter(isRow));
    if (page.length < MIRROR_PAGE) {
      return rows;
    }
  }
}

// --- reads ----------------------------------------------------------------

async function readCollection(
  pathname: string,
  params: URLSearchParams,
): Promise<unknown> {
  const entity = collectionEntity(pathname);
  if (entity === null) {
    throw new OfflineError(
      `The offline reader does not support ${pathname}. Only the accounts, categories, transactions, subscriptions, budgets, goals and FX rates lists are available.`,
    );
  }
  switch (entity) {
    case "account":
      return readAccounts(params);
    case "category":
      return readCategories(params);
    case "transaction":
      return readTransactions(params);
    case "subscription":
      return readSubscriptions(params);
    case "budget":
      return readBudgets(params);
    case "goal":
      return readGoals(params);
    case "fx_rate":
      return readFxRates(params);
    default:
      throw new OfflineError(`Unsupported entity: ${entity}`);
  }
}

async function readAccounts(params: URLSearchParams): Promise<Account[]> {
  assertParams(params, ["include_archived"]);
  const includeArchived = params.get("include_archived") === "true";
  const rows = await mirrorRows("account");
  return rows
    .filter((row) => includeArchived || row.archived_at == null)
    .map(accountOut);
}

async function readCategories(params: URLSearchParams): Promise<Category[]> {
  assertParams(params, ["kind"]);
  const kind = params.get("kind");
  const rows = await mirrorRows("category");
  return sortRows(
    rows.filter((row) => kind === null || row.kind === kind),
    "name",
    "id",
    "asc",
  ).map(categoryOut);
}

async function readTransactions(params: URLSearchParams): Promise<TransactionPage> {
  assertParams(params, [
    "from",
    "to",
    "account_id",
    "category_id",
    "q",
    "limit",
    "cursor",
  ]);
  const from = params.get("from");
  const to = params.get("to");
  const accountId = params.get("account_id");
  const categoryId = params.get("category_id");
  const needle = params.get("q")?.toLowerCase() ?? null;
  // GET /v1/transactions defaults to 50 rows and caps a page at 200.
  const limit = readIntegerParam("limit", params.get("limit"), 1, 200) ?? 50;
  const cursor = params.get("cursor");
  const offset = cursor === null ? 0 : decodeCursor(cursor);

  const rows = (await mirrorRows("transaction")).filter((row) => {
    const date = textOf(row, "date");
    if (from !== null && date < from) {
      return false;
    }
    if (to !== null && date > to) {
      return false;
    }
    if (accountId !== null && row.account_id !== accountId) {
      return false;
    }
    if (categoryId !== null && row.category_id !== categoryId) {
      return false;
    }
    if (needle !== null) {
      const counterparty = textOf(row, "counterparty").toLowerCase();
      const description = textOf(row, "description").toLowerCase();
      if (!counterparty.includes(needle) && !description.includes(needle)) {
        return false;
      }
    }
    return true;
  });

  // The API orders by date, then id, both descending (a UUIDv7 id sorts by
  // creation time). Paging is an offset over that same order.
  const ordered = sortRows(rows, "date", "id", "desc");
  const items = ordered.slice(offset, offset + limit).map(transactionOut);
  const next = offset + items.length;
  return {
    items,
    next_cursor: items.length > 0 && next < ordered.length ? encodeCursor(next) : null,
  };
}

async function readSubscriptions(params: URLSearchParams): Promise<Subscription[]> {
  assertParams(params, ["status", "renewing_days"]);
  const status = params.get("status");
  const renewingDays = readIntegerParam("renewing_days", params.get("renewing_days"), 0, 365);

  let rows = await mirrorRows("subscription");
  if (status !== null) {
    rows = rows.filter((row) => row.status === status);
  }
  if (renewingDays !== null) {
    // GET /v1/subscriptions keeps next_renewal <= today + renewing_days.
    const threshold = addDays(todayIso(), renewingDays);
    rows = rows.filter((row) => textOf(row, "next_renewal") <= threshold);
  }
  return sortRows(rows, "next_renewal", "id", "asc").map(subscriptionOut);
}

async function readBudgets(params: URLSearchParams): Promise<Budget[]> {
  assertParams(params, ["period"]);
  const period = params.get("period");
  const rows = await mirrorRows("budget");
  return sortRows(
    rows.filter((row) => period === null || row.period === period),
    "created_at",
    "id",
    "asc",
  ).map(budgetOut);
}

async function readGoals(params: URLSearchParams): Promise<Goal[]> {
  assertParams(params, []);
  const [rows, accounts, transactions] = await Promise.all([
    mirrorRows("goal"),
    mirrorRows("account"),
    mirrorRows("transaction"),
  ]);
  const balances = accountBalanceMap(accounts.map(accountOut), transactions.map(transactionOut));
  const today = todayIso();
  return sortRows(rows, "created_at", "id", "asc").map((row) =>
    goalOutWithMetrics(row, balances, today),
  );
}

async function readFxRates(params: URLSearchParams): Promise<FxRate[]> {
  assertParams(params, []);
  const rows = await mirrorRows("fx_rate");
  return sortRows(rows, "created_at", "id", "asc").map(fxRateOut);
}

// --- writes ---------------------------------------------------------------

/** The create fields each API schema accepts. */
const CREATE_FIELDS: Record<string, readonly string[]> = {
  account: ["name", "type", "currency", "institution", "opening_balance_minor"],
  category: ["name", "kind", "parent_id", "color", "bucket"],
  transaction: [
    "account_id",
    "date",
    "amount_minor",
    "currency",
    "counterparty",
    "description",
    "category_id",
    "notes",
    "source",
    "external_id",
  ],
  subscription: [
    "merchant",
    "amount_minor",
    "currency",
    "cadence",
    "next_renewal",
    "status",
    "confidence",
    "direction",
  ],
  budget: ["category_id", "period", "amount_minor", "currency", "rollover"],
  goal: ["name", "target_minor", "currency", "target_date", "account_id", "priority"],
  fx_rate: ["from_currency", "to_currency", "rate_date", "rate_micros", "source"],
};

/** Update schemas accept the create fields; accounts also take `archived`. */
const PATCH_FIELDS: Record<string, readonly string[]> = {
  ...CREATE_FIELDS,
  account: [...CREATE_FIELDS.account, "archived"],
};

async function writeCollection(
  method: string,
  pathname: string,
  body: unknown,
): Promise<unknown> {
  const segments = segmentsOf(pathname);
  const entity =
    segments[0] === "v1" && segments.length >= 2
      ? COLLECTIONS[segments[1]]
      : undefined;
  if (entity === undefined || segments.length < 2 || segments.length > 3) {
    throw unsupportedWrite(method, pathname);
  }
  const pathId = segments.length === 3 ? decodeURIComponent(segments[2]) : null;

  if (method === "POST") {
    if (pathId !== null) {
      throw unsupportedWrite(method, pathname);
    }
    const payload = objectBody(body, method);
    assertFields(entity, payload, CREATE_FIELDS[entity]);
    const result = await nativeOrThrow(() => nativeCreate(entity, payload));
    return projectWrittenRow(entity, result.entityId);
  }

  if (method === "PATCH") {
    if (pathId === null) {
      throw unsupportedWrite(method, pathname);
    }
    const payload = objectBody(body, method);
    assertFields(entity, payload, PATCH_FIELDS[entity]);
    const translated = entity === "account" ? translateAccountPatch(payload) : payload;
    if (Object.keys(translated).length === 0) {
      throw new OfflineError(
        `The offline writer needs at least one field to update ${PLURALS[entity]}.`,
      );
    }
    const result = await nativeOrThrow(() => nativeUpdate(entity, pathId, translated));
    return projectWrittenRow(entity, result.entityId);
  }

  if (method === "DELETE") {
    if (pathId === null) {
      throw unsupportedWrite(method, pathname);
    }
    await nativeOrThrow(() => nativeDelete(entity, pathId));
    // The API answers 204, so the client returns undefined.
    return undefined;
  }

  throw unsupportedWrite(method, pathname);
}

function unsupportedWrite(method: string, pathname: string): OfflineError {
  return new OfflineError(
    `The offline writer does not support ${method} ${pathname}. Only the mirrored collections accept local writes.`,
  );
}

/** Wraps a native command rejection (a plain string) in an ``OfflineError``. */
async function nativeOrThrow<T>(operation: () => Promise<T>): Promise<T> {
  try {
    return await operation();
  } catch (error) {
    throw new OfflineError(nativeErrorMessage(error));
  }
}

/** A write needs a JSON object; the client never sends anything else. */
function objectBody(body: unknown, method: string): Row {
  if (typeof body !== "object" || body === null || Array.isArray(body)) {
    throw new OfflineError(
      `The offline writer needs a JSON object body for a ${method} request.`,
    );
  }
  return body as Row;
}

function assertFields(entity: string, payload: Row, allowed: readonly string[]): void {
  for (const key of Object.keys(payload)) {
    if (!allowed.includes(key)) {
      throw new OfflineError(
        `The offline writer does not support the "${key}" field for ${PLURALS[entity]}.`,
      );
    }
  }
}

/** PATCH /v1/accounts takes `archived`; the mirror stores `archived_at`. */
function translateAccountPatch(payload: Row): Row {
  const { archived, ...rest } = payload;
  if (archived === undefined) {
    return rest;
  }
  if (typeof archived !== "boolean") {
    throw new OfflineError(
      'The offline writer needs the "archived" field of an account patch to be a boolean.',
    );
  }
  return { ...rest, archived_at: archived ? new Date().toISOString() : null };
}

async function projectWrittenRow(entity: string, entityId: string): Promise<unknown> {
  const row = await nativeOrThrow(() => nativeGet(entity, entityId));
  if (!isRow(row)) {
    throw new OfflineError("The local store did not return the written row.");
  }
  if (entity === "goal") {
    const [accounts, transactions] = await Promise.all([
      mirrorRows("account"),
      mirrorRows("transaction"),
    ]);
    const balances = accountBalanceMap(
      accounts.map(accountOut),
      transactions.map(transactionOut),
    );
    return goalOutWithMetrics(row, balances, todayIso());
  }
  return toOut(entity, row);
}

// --- projections ----------------------------------------------------------

const ACCOUNT_KEYS = [
  "id",
  "name",
  "type",
  "currency",
  "institution",
  "opening_balance_minor",
  "archived_at",
  "version",
  "created_at",
  "updated_at",
] as const;

const CATEGORY_KEYS = [
  "id",
  "parent_id",
  "name",
  "kind",
  "color",
  "bucket",
  "version",
  "created_at",
  "updated_at",
] as const;

const TRANSACTION_KEYS = [
  "id",
  "account_id",
  "date",
  "amount_minor",
  "currency",
  "counterparty",
  "description",
  "category_id",
  "notes",
  "source",
  "external_id",
  "transfer_id",
  "version",
  "created_at",
  "updated_at",
] as const;

const SUBSCRIPTION_KEYS = [
  "id",
  "merchant",
  "amount_minor",
  "currency",
  "cadence",
  "next_renewal",
  "status",
  "confidence",
  "direction",
  "version",
  "created_at",
  "updated_at",
] as const;

const BUDGET_KEYS = [
  "id",
  "category_id",
  "period",
  "amount_minor",
  "currency",
  "version",
  "created_at",
  "updated_at",
] as const;

const GOAL_KEYS = [
  "id",
  "name",
  "target_minor",
  "currency",
  "target_date",
  "account_id",
  "priority",
  "version",
  "created_at",
  "updated_at",
] as const;

const FX_RATE_KEYS = [
  "id",
  "from_currency",
  "to_currency",
  "rate_date",
  "rate_micros",
  "source",
  "version",
  "created_at",
  "updated_at",
] as const;

function project(row: Row, keys: readonly string[]): Row {
  const document: Row = {};
  for (const key of keys) {
    document[key] = row[key] ?? null;
  }
  return document;
}

function toOut(entity: string, row: Row): unknown {
  switch (entity) {
    case "account":
      return accountOut(row);
    case "category":
      return categoryOut(row);
    case "transaction":
      return transactionOut(row);
    case "subscription":
      return subscriptionOut(row);
    case "budget":
      return budgetOut(row);
    case "goal":
      return goalOut(row);
    case "fx_rate":
      return fxRateOut(row);
    default:
      throw new OfflineError(`Unsupported entity: ${entity}`);
  }
}

function accountOut(row: Row): Account {
  return project(row, ACCOUNT_KEYS) as unknown as Account;
}

function categoryOut(row: Row): Category {
  return project(row, CATEGORY_KEYS) as unknown as Category;
}

function transactionOut(row: Row): Transaction {
  return project(row, TRANSACTION_KEYS) as unknown as Transaction;
}

function subscriptionOut(row: Row): Subscription {
  return project(row, SUBSCRIPTION_KEYS) as unknown as Subscription;
}

function budgetOut(row: Row): Budget {
  const rollover = row.rollover === true || Number(row.rollover) === 1;
  return { ...project(row, BUDGET_KEYS), rollover } as unknown as Budget;
}

function goalOut(row: Row): Goal {
  return {
    ...project(row, GOAL_KEYS),
    progress_minor: 0,
    required_monthly_minor: 0,
    months_left: 0,
    buffer_minor: 0,
  } as unknown as Goal;
}

/** Opening balance plus every live transaction amount, keyed by account id. */
function accountBalanceMap(
  accounts: Account[],
  transactions: Transaction[],
): Map<string, number> {
  const balances = new Map<string, number>();
  for (const account of accounts) {
    balances.set(account.id, account.opening_balance_minor);
  }
  for (const transaction of transactions) {
    const current = balances.get(transaction.account_id);
    if (current !== undefined) {
      balances.set(transaction.account_id, current + transaction.amount_minor);
    }
  }
  return balances;
}

/**
 * The goal fields the API computes on read: the linked account balance is the
 * progress and the required monthly amount follows services/planning.py.
 */
function goalOutWithMetrics(row: Row, balances: Map<string, number>, today: string): Goal {
  const goal = goalOut(row);
  const progress = goal.account_id ? (balances.get(goal.account_id) ?? 0) : 0;
  const target = /^(\d{4})-(\d{2})-(\d{2})$/.exec(goal.target_date);
  const current = /^(\d{4})-(\d{2})-(\d{2})$/.exec(today);
  const monthsLeft =
    target && current
      ? Math.max(
          (Number(target[1]) - Number(current[1])) * 12 +
            (Number(target[2]) - Number(current[2])),
          0,
        )
      : 0;
  const remaining = Math.max(goal.target_minor - progress, 0);
  const divisor = BigInt(Math.max(monthsLeft, 1));
  const required =
    remaining > 0 ? Number((BigInt(remaining) + divisor - 1n) / divisor) : 0;
  return {
    ...goal,
    progress_minor: progress,
    months_left: monthsLeft,
    required_monthly_minor: required,
    buffer_minor: Math.max(progress - goal.target_minor, 0),
  };
}

function fxRateOut(row: Row): FxRate {
  return project(row, FX_RATE_KEYS) as unknown as FxRate;
}

// --- query helpers --------------------------------------------------------

function assertParams(params: URLSearchParams, allowed: readonly string[]): void {
  for (const key of new Set(params.keys())) {
    if (!allowed.includes(key)) {
      throw new OfflineError(
        `The offline reader does not support the "${key}" filter.`,
      );
    }
  }
}

function readIntegerParam(
  name: string,
  raw: string | null,
  min: number,
  max: number,
): number | null {
  if (raw === null) {
    return null;
  }
  const value = Number(raw);
  if (!Number.isInteger(value) || value < min || value > max) {
    throw new OfflineError(
      `The offline reader received an invalid "${name}" value: ${raw}.`,
    );
  }
  return value;
}

function textOf(row: Row, key: string): string {
  const value = row[key];
  return typeof value === "string" ? value : "";
}

function compareText(left: string, right: string): number {
  if (left === right) {
    return 0;
  }
  return left < right ? -1 : 1;
}

/** Orders rows by a primary text column, then by id, like the API queries. */
function sortRows(
  rows: Row[],
  primary: string,
  secondary: string,
  direction: "asc" | "desc",
): Row[] {
  const sign = direction === "asc" ? 1 : -1;
  return [...rows].sort((left, right) => {
    const first = compareText(textOf(left, primary), textOf(right, primary));
    if (first !== 0) {
      return first * sign;
    }
    return compareText(textOf(left, secondary), textOf(right, secondary)) * sign;
  });
}

/** The opaque paging cursor: base64url of the offset in the API order. */
function encodeCursor(offset: number): string {
  const encoded = btoa(JSON.stringify({ offset }));
  return encoded.replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function decodeCursor(raw: string): number {
  let offset: unknown;
  try {
    const standard = raw.replace(/-/g, "+").replace(/_/g, "/");
    const padded = standard.padEnd(Math.ceil(standard.length / 4) * 4, "=");
    const parsed: unknown = JSON.parse(atob(padded));
    offset = isRow(parsed) ? parsed.offset : undefined;
  } catch {
    offset = undefined;
  }
  if (typeof offset !== "number" || !Number.isInteger(offset) || offset < 0) {
    throw new OfflineError("The offline reader received an invalid transaction cursor.");
  }
  return offset;
}

function todayIso(): string {
  return new Date().toISOString().slice(0, 10);
}

function addDays(date: string, days: number): string {
  const value = new Date(`${date}T00:00:00.000Z`);
  value.setUTCDate(value.getUTCDate() + days);
  return value.toISOString().slice(0, 10);
}
