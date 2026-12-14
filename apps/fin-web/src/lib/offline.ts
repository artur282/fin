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
  nativeStatus,
  nativeUpdate,
  type NativeStatus,
} from "./native";
import type {
  Account,
  Budget,
  Category,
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

/** True when requests should be served from the native mirror. */
export function offlineActive(): boolean {
  if (typeof navigator === "undefined") {
    return false;
  }
  return navigator.onLine === false && nativeAvailable();
}

/**
 * Serves one API request from the mirror, or throws an {@link OfflineError}.
 * The caller checks {@link offlineActive} first; this function assumes offline.
 */
export async function offlineRequest(
  path: string,
  options: OfflineRequestInit = {},
): Promise<unknown> {
  const { pathname, params } = parseTarget(path);
  const method = (options.method ?? "GET").toUpperCase();

  const feature = onlineOnlyFeature(pathname);
  if (feature !== null) {
    throw new OfflineError(`${feature} is only available online.${ONLINE_SUFFIX}`);
  }

  await requireSyncedMirror();

  if (method === "GET") {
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
};

const PLURALS: Record<string, string> = {
  account: "accounts",
  category: "categories",
  transaction: "transactions",
  subscription: "subscriptions",
  budget: "budgets",
  goal: "goals",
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
  { path: "/v1/reports", feature: "Reports" },
  { path: "/v1/forecast", feature: "Forecasting" },
  { path: "/v1/imports", feature: "Importing" },
  { path: "/v1/ai", feature: "AI assistance" },
  { path: "/v1/accounts/balances", feature: "Account balances" },
  { path: "/v1/budgets/status", feature: "Budget status" },
  { path: "/v1/subscriptions/detect", feature: "Subscription detection" },
];

function onlineOnlyFeature(pathname: string): string | null {
  for (const entry of ONLINE_ONLY) {
    if (pathname === entry.path || pathname.startsWith(entry.path + "/")) {
      return entry.feature;
    }
  }
  return null;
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

async function mirrorRows(entity: string): Promise<Row[]> {
  const rows = await nativeList(entity);
  return rows.filter(isRow);
}

// --- reads ----------------------------------------------------------------

async function readCollection(
  pathname: string,
  params: URLSearchParams,
): Promise<unknown> {
  const entity = collectionEntity(pathname);
  if (entity === null) {
    throw new OfflineError(
      `The offline reader does not support ${pathname}. Only the accounts, categories, transactions, subscriptions, budgets and goals lists are available.`,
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
  const rows = await mirrorRows("goal");
  return sortRows(rows, "created_at", "id", "asc").map(goalOut);
}

// --- writes ---------------------------------------------------------------

/** The create fields each API schema accepts. */
const CREATE_FIELDS: Record<string, readonly string[]> = {
  account: ["name", "type", "currency", "institution", "opening_balance_minor"],
  category: ["name", "kind", "parent_id", "color"],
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
  ],
  budget: ["category_id", "period", "amount_minor", "currency", "rollover"],
  goal: ["name", "target_minor", "currency", "target_date", "account_id"],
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
    const result = await nativeCreate(entity, payload);
    return projectWrittenRow(entity, result.entityId);
  }

  if (method === "PATCH") {
    if (pathId === null || entity === "transaction") {
      throw editingNotAvailable(entity);
    }
    const payload = objectBody(body, method);
    assertFields(entity, payload, PATCH_FIELDS[entity]);
    const translated = entity === "account" ? translateAccountPatch(payload) : payload;
    if (Object.keys(translated).length === 0) {
      throw new OfflineError(
        `The offline writer needs at least one field to update ${PLURALS[entity]}.`,
      );
    }
    const result = await nativeUpdate(entity, pathId, translated);
    return projectWrittenRow(entity, result.entityId);
  }

  if (method === "DELETE") {
    if (pathId === null || entity === "transaction") {
      throw deletingNotAvailable(entity);
    }
    await nativeDelete(entity, pathId);
    // The API answers 204, so the client returns undefined.
    return undefined;
  }

  throw unsupportedWrite(method, pathname);
}

function unsupportedWrite(method: string, pathname: string): OfflineError {
  return new OfflineError(
    `The offline writer does not support ${method} ${pathname}. Only the six mirrored collections accept local writes.`,
  );
}

function editingNotAvailable(entity: string): OfflineError {
  return new OfflineError(
    entity === "transaction"
      ? "Editing a transaction is not available offline."
      : `Editing ${PLURALS[entity]} is not available offline.`,
  );
}

function deletingNotAvailable(entity: string): OfflineError {
  return new OfflineError(
    entity === "transaction"
      ? "Deleting a transaction is not available offline."
      : `Deleting ${PLURALS[entity]} is not available offline.`,
  );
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
  const row = await nativeGet(entity, entityId);
  if (!isRow(row)) {
    throw new OfflineError("The local store did not return the written row.");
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
  // The mirror has no balance data; the API always serializes progress_minor.
  return { ...project(row, GOAL_KEYS), progress_minor: 0 } as unknown as Goal;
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
