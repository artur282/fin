import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { api } from "./api";
import {
  localFallbackActive,
  offlineActive,
  offlineRequest,
  resetLocalMode,
  setLocalFallback,
} from "./offline";
import { fetchAllTransactions } from "./queries";
import type { TauriGlobal } from "./native";

type Row = Record<string, unknown>;

const ACCOUNT_ID = "0194f0a0-0000-7000-8000-000000000001";
const ARCHIVED_ID = "0194f0a0-0000-7000-8000-000000000002";
const CATEGORY_FOOD = "0194f0a0-0000-7000-8000-0000000000c1";
const CATEGORY_SALARY = "0194f0a0-0000-7000-8000-0000000000c2";
const CATEGORY_RENT = "0194f0a0-0000-7000-8000-0000000000c3";
const TX_RECENT = "0194f0a0-0000-7000-8000-0000000000a3";
const TX_SAME_DAY = "0194f0a0-0000-7000-8000-0000000000a2";
const TX_OLD = "0194f0a0-0000-7000-8000-0000000000a1";
const SUB_NEAR = "0194f0a0-0000-7000-8000-0000000000b1";
const SUB_FAR = "0194f0a0-0000-7000-8000-0000000000b2";
const BUDGET_MONTH = "0194f0a0-0000-7000-8000-0000000000d1";
const BUDGET_YEAR = "0194f0a0-0000-7000-8000-0000000000d2";
const GOAL_ID = "0194f0a0-0000-7000-8000-0000000000e1";
const FX_RATE_ID = "0194f0a0-0000-7000-8000-0000000000e2";
const WRITTEN_ID = "0194f0a0-0000-7000-8000-0000000000f1";

const MIRROR_STAMP = "2026-12-01T08:00:00.000Z";

function accountRow(overrides: Row = {}): Row {
  return {
    id: ACCOUNT_ID,
    name: "Everyday",
    type: "checking",
    currency: "EUR",
    institution: "Bank",
    opening_balance_minor: 10_000,
    archived_at: null,
    version: 3,
    created_at: MIRROR_STAMP,
    updated_at: MIRROR_STAMP,
    deleted_at: null,
    ...overrides,
  };
}

function categoryRow(id: string, name: string, kind: string, bucket: string | null = null): Row {
  return {
    id,
    parent_id: null,
    name,
    kind,
    color: null,
    bucket,
    version: 1,
    created_at: MIRROR_STAMP,
    updated_at: MIRROR_STAMP,
    deleted_at: null,
  };
}

function transactionRow(overrides: Row = {}): Row {
  return {
    id: TX_OLD,
    account_id: ACCOUNT_ID,
    date: "2026-12-01",
    amount_minor: -1_500,
    currency: "EUR",
    counterparty: "Mercadona",
    description: null,
    category_id: CATEGORY_FOOD,
    notes: null,
    source: "manual",
    external_id: null,
    transfer_id: null,
    version: 1,
    created_at: MIRROR_STAMP,
    updated_at: MIRROR_STAMP,
    deleted_at: null,
    ...overrides,
  };
}

function subscriptionRow(overrides: Row = {}): Row {
  return {
    id: SUB_NEAR,
    merchant: "Netflix",
    amount_minor: 1_299,
    currency: "EUR",
    cadence: "monthly",
    next_renewal: "2026-12-20",
    status: "confirmed",
    confidence: 90,
    direction: "expense",
    version: 1,
    created_at: MIRROR_STAMP,
    updated_at: MIRROR_STAMP,
    deleted_at: null,
    ...overrides,
  };
}

function budgetRow(overrides: Row = {}): Row {
  return {
    id: BUDGET_MONTH,
    category_id: CATEGORY_FOOD,
    period: "month",
    amount_minor: 30_000,
    currency: "EUR",
    rollover: 0,
    version: 1,
    created_at: MIRROR_STAMP,
    updated_at: MIRROR_STAMP,
    deleted_at: null,
    ...overrides,
  };
}

function goalRow(overrides: Row = {}): Row {
  return {
    id: GOAL_ID,
    name: "Car",
    target_minor: 500_000,
    currency: "EUR",
    target_date: "2027-06-01",
    account_id: ACCOUNT_ID,
    priority: 100,
    version: 1,
    created_at: MIRROR_STAMP,
    updated_at: MIRROR_STAMP,
    deleted_at: null,
    ...overrides,
  };
}

function fxRateRow(overrides: Row = {}): Row {
  return {
    id: FX_RATE_ID,
    from_currency: "USD",
    to_currency: "EUR",
    rate_date: "2026-12-01",
    rate_micros: 900_000,
    source: "manual",
    version: 1,
    created_at: MIRROR_STAMP,
    updated_at: MIRROR_STAMP,
    deleted_at: null,
    ...overrides,
  };
}

interface FakeMirror {
  rows: Record<string, Row[]>;
  bootstrapped?: boolean;
  /** The device profile the bridge reports; absent means a first run. */
  profile?: { mode: "local" | "server"; base_currency?: string } | null;
  /** Local AI seam: keyring secrets and provider transport. */
  aiSecrets?: Map<string, string>;
  aiChat?: (request: Record<string, unknown>) => unknown;
  aiProbe?: () => unknown;
}

type InvokeMock = ReturnType<
  typeof vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>
>;

/**
 * A fake desktop bridge over an in-memory mirror. It follows the store's
 * contract: local_list hides tombstones, local_get returns the raw row, and a
 * write merges the patch into the row.
 */
function installBridge(mirror: FakeMirror): InvokeMock {
  let counter = 0;
  const invoke = vi.fn<
    (command: string, args?: Record<string, unknown>) => Promise<unknown>
  >(async (command, args) => {
    const entity = String(args?.entity ?? "");
    const rows = mirror.rows[entity] ?? [];
    switch (command) {
      case "local_status":
        return {
          pending: 0,
          conflicts: 0,
          last_seq: 0,
          bootstrap_done: mirror.bootstrapped ?? true,
        };
      case "local_profile":
        if (!mirror.profile) {
          return null;
        }
        return {
          mode: mirror.profile.mode,
          profile_id: "profile-1",
          base_currency: mirror.profile.base_currency ?? "EUR",
          created_at: MIRROR_STAMP,
        };
      case "local_list": {
        const offset = Number(args?.offset ?? 0);
        const limit = Number(args?.limit ?? 500);
        return rows
          .filter((row) => row.deleted_at == null)
          .slice(offset, offset + limit);
      }
      case "local_get": {
        const entityId = String(args?.entityId ?? "");
        return rows.find((row) => row.id === entityId) ?? null;
      }
      case "local_create": {
        counter += 1;
        const payload = { ...(args?.payload as Row) };
        const entityId = typeof payload.id === "string" ? payload.id : WRITTEN_ID;
        const row: Row = {
          ...payload,
          id: entityId,
          version: 1,
          created_at: MIRROR_STAMP,
          updated_at: MIRROR_STAMP,
          deleted_at: null,
        };
        mirror.rows[entity] = [...rows, row];
        return { entityId, mutationId: "mutation-" + counter, version: 1 };
      }
      case "local_update": {
        counter += 1;
        const entityId = String(args?.entityId ?? "");
        const index = rows.findIndex((row) => row.id === entityId);
        if (index < 0) {
          throw "no active " + entity + " row with id " + entityId;
        }
        const patch = (args?.payload as Row) ?? {};
        const version = Number(rows[index].version) + 1;
        const row: Row = { ...rows[index], ...patch, version, updated_at: MIRROR_STAMP };
        rows[index] = row;
        return { entityId, mutationId: "mutation-" + counter, version };
      }
      case "local_delete": {
        counter += 1;
        const entityId = String(args?.entityId ?? "");
        const index = rows.findIndex((row) => row.id === entityId);
        if (index < 0) {
          throw "no active " + entity + " row with id " + entityId;
        }
        const version = Number(rows[index].version) + 1;
        rows[index] = { ...rows[index], version, deleted_at: MIRROR_STAMP };
        return { entityId, mutationId: "mutation-" + counter, version };
      }
      case "local_ai_save_secret": {
        mirror.aiSecrets?.set(String(args?.providerId ?? ""), String(args?.apiKey ?? ""));
        return undefined;
      }
      case "local_ai_delete_secret": {
        mirror.aiSecrets?.delete(String(args?.providerId ?? ""));
        return undefined;
      }
      case "local_ai_chat": {
        if (!mirror.aiChat) {
          throw new Error("no fake local_ai_chat configured");
        }
        return await mirror.aiChat((args?.request as Record<string, unknown>) ?? {});
      }
      case "local_ai_probe": {
        if (!mirror.aiProbe) {
          throw new Error("no fake local_ai_probe configured");
        }
        return await mirror.aiProbe();
      }
      default:
        throw new Error("unexpected command " + command);
    }
  });
  const tauri: TauriGlobal = { core: { invoke } };
  window.__TAURI__ = tauri;
  return invoke;
}

function setOnline(value: boolean): void {
  Object.defineProperty(window.navigator, "onLine", {
    configurable: true,
    get: () => value,
  });
}

function restoreConnection(): void {
  delete (window.navigator as { onLine?: boolean }).onLine;
}

/** The latest call of one command, which is what the last action produced. */
function callOf(
  invoke: InvokeMock,
  command: string,
): [string, Record<string, unknown>?] | null {
  const calls = invoke.mock.calls.filter(([name]) => name === command);
  const call = calls[calls.length - 1];
  return call ? [call[0], call[1] as Record<string, unknown> | undefined] : null;
}

const FULL_ACCOUNTS: FakeMirror = {
  rows: {
    account: [
      accountRow(),
      accountRow({
        id: ARCHIVED_ID,
        name: "Old card",
        type: "credit_card",
        archived_at: "2026-11-30T00:00:00.000Z",
        created_at: "2026-11-01T08:00:00.000Z",
      }),
    ],
  },
};

describe("offline request layer", () => {
  beforeEach(() => {
    setOnline(true);
    delete window.__TAURI__;
  });

  afterEach(() => {
    restoreConnection();
    delete window.__TAURI__;
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it("is inactive in a browser without the desktop bridge, even when offline", () => {
    setOnline(false);
    expect(offlineActive()).toBe(false);

    installBridge(FULL_ACCOUNTS);
    expect(offlineActive()).toBe(true);

    setOnline(true);
    expect(offlineActive()).toBe(false);
  });

  it("keeps the HTTP client untouched while online", async () => {
    const invoke = installBridge(FULL_ACCOUNTS);
    const fetchMock = vi.fn(async () => new Response(JSON.stringify([])));
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.accounts()).resolves.toEqual([]);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(String((fetchMock.mock.calls[0] as unknown[])[0])).toBe(
      "/v1/accounts?include_archived=true",
    );
    expect(
      callOf(invoke, "local_list"),
      "a server profile keeps the HTTP data path; only the profile is read locally",
    ).toBeNull();
  });

  it("keeps the HTTP client in a plain browser while offline", async () => {
    setOnline(false);
    const fetchMock = vi.fn(async () => new Response(JSON.stringify([])));
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.accounts()).resolves.toEqual([]);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("reads accounts from the mirror in the API shape", async () => {
    setOnline(false);
    const invoke = installBridge(FULL_ACCOUNTS);
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.accounts()).resolves.toEqual([
      {
        id: ACCOUNT_ID,
        name: "Everyday",
        type: "checking",
        currency: "EUR",
        institution: "Bank",
        opening_balance_minor: 10_000,
        archived_at: null,
        version: 3,
        created_at: MIRROR_STAMP,
        updated_at: MIRROR_STAMP,
      },
      {
        id: ARCHIVED_ID,
        name: "Old card",
        type: "credit_card",
        currency: "EUR",
        institution: "Bank",
        opening_balance_minor: 10_000,
        archived_at: "2026-11-30T00:00:00.000Z",
        version: 3,
        created_at: "2026-11-01T08:00:00.000Z",
        updated_at: MIRROR_STAMP,
      },
    ]);
    expect(fetchMock).not.toHaveBeenCalled();
    expect(callOf(invoke, "local_list")?.[1]).toEqual({
      entity: "account",
      limit: 500,
      offset: 0,
    });
  });

  it("drops archived accounts unless the request asks for them", async () => {
    setOnline(false);
    installBridge(FULL_ACCOUNTS);

    const rows = (await offlineRequest("/v1/accounts?include_archived=false", {})) as Row[];
    expect(rows.map((row) => row.id)).toEqual([ACCOUNT_ID]);

    const all = (await offlineRequest("/v1/accounts?include_archived=true", {})) as Row[];
    expect(all).toHaveLength(2);
  });

  it("reads categories filtered by kind and ordered by name like the API", async () => {
    setOnline(false);
    installBridge({
      rows: {
        category: [
          categoryRow(CATEGORY_SALARY, "salary", "income"),
          categoryRow(CATEGORY_RENT, "Rent", "expense"),
          categoryRow(CATEGORY_FOOD, "food", "expense"),
        ],
      },
    });

    const all = await api.categories();
    expect(all.map((row) => row.name)).toEqual(["Rent", "food", "salary"]);
    expect(all[0]).toEqual({
      id: CATEGORY_RENT,
      parent_id: null,
      name: "Rent",
      kind: "expense",
      color: null,
      bucket: null,
      version: 1,
      created_at: MIRROR_STAMP,
      updated_at: MIRROR_STAMP,
    });

    const expenses = await api.expenseCategories();
    expect(expenses.map((row) => row.name)).toEqual(["Rent", "food"]);
  });

  it("pages transactions by date and id descending with an opaque cursor", async () => {
    setOnline(false);
    installBridge({
      rows: {
        transaction: [
          transactionRow(),
          transactionRow({
            id: TX_SAME_DAY,
            date: "2026-12-05",
            counterparty: "Netflix",
            description: "Monthly plan",
            category_id: null,
          }),
          transactionRow({
            id: TX_RECENT,
            date: "2026-12-05",
            counterparty: null,
            description: "Rent",
            category_id: CATEGORY_RENT,
            account_id: ARCHIVED_ID,
          }),
        ],
      },
    });

    const first = await api.transactions({ limit: 2 });
    expect(first.items.map((row) => row.id)).toEqual([TX_RECENT, TX_SAME_DAY]);
    expect(first.items[0]).toEqual({
      id: TX_RECENT,
      account_id: ARCHIVED_ID,
      date: "2026-12-05",
      amount_minor: -1_500,
      currency: "EUR",
      counterparty: null,
      description: "Rent",
      category_id: CATEGORY_RENT,
      notes: null,
      source: "manual",
      external_id: null,
      transfer_id: null,
      version: 1,
      created_at: MIRROR_STAMP,
      updated_at: MIRROR_STAMP,
    });
    expect(first.next_cursor).toEqual(expect.any(String));
    expect(first.next_cursor).not.toBe(TX_SAME_DAY);

    const second = await api.transactions({ limit: 2, cursor: first.next_cursor ?? undefined });
    expect(second.items.map((row) => row.id)).toEqual([TX_OLD]);
    expect(second.next_cursor).toBeNull();
  });

  it("applies the transaction filters the API supports", async () => {
    setOnline(false);
    installBridge({
      rows: {
        transaction: [
          transactionRow(),
          transactionRow({
            id: TX_SAME_DAY,
            date: "2026-12-05",
            counterparty: "Netflix",
            description: "Monthly plan",
            category_id: null,
          }),
          transactionRow({
            id: TX_RECENT,
            date: "2026-12-10",
            counterparty: null,
            description: "Rent",
            category_id: CATEGORY_RENT,
            account_id: ARCHIVED_ID,
          }),
        ],
      },
    });

    const fromTo = await api.transactions({ from: "2026-12-02", to: "2026-12-08" });
    expect(fromTo.items.map((row) => row.id)).toEqual([TX_SAME_DAY]);

    const byAccount = await api.transactions({ account_id: ARCHIVED_ID });
    expect(byAccount.items.map((row) => row.id)).toEqual([TX_RECENT]);

    const byCategory = await api.transactions({ category_id: CATEGORY_FOOD });
    expect(byCategory.items.map((row) => row.id)).toEqual([TX_OLD]);

    const byText = await api.transactions({ q: "NET" });
    expect(byText.items.map((row) => row.id)).toEqual([TX_SAME_DAY]);

    const byDescription = await api.transactions({ q: "rent" });
    expect(byDescription.items.map((row) => row.id)).toEqual([TX_RECENT]);

    const defaultLimit = await api.transactions();
    expect(defaultLimit.items).toHaveLength(3);
    expect(defaultLimit.next_cursor).toBeNull();
  });

  it("rejects a cursor the offline reader did not mint", async () => {
    setOnline(false);
    installBridge({ rows: { transaction: [transactionRow()] } });

    await expect(api.transactions({ cursor: "not-a-cursor" })).rejects.toThrow(
      "The offline reader received an invalid transaction cursor.",
    );
  });

  it("reads subscriptions filtered by status and by the renewal window", async () => {
    setOnline(false);
    installBridge({
      rows: {
        subscription: [
          subscriptionRow({ id: SUB_FAR, next_renewal: "2027-01-15", status: "detected" }),
          subscriptionRow({ id: SUB_NEAR, next_renewal: "2026-12-21" }),
        ],
      },
    });

    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-12-14T09:30:00.000Z"));

    const confirmed = await api.subscriptions({ status: "confirmed" });
    expect(confirmed.map((row) => row.id)).toEqual([SUB_NEAR]);
    expect(confirmed[0]).toEqual({
      id: SUB_NEAR,
      merchant: "Netflix",
      amount_minor: 1_299,
      currency: "EUR",
      cadence: "monthly",
      next_renewal: "2026-12-21",
      status: "confirmed",
      confidence: 90,
      direction: "expense",
      version: 1,
      created_at: MIRROR_STAMP,
      updated_at: MIRROR_STAMP,
    });

    const renewing = await api.subscriptions({ renewing_days: 7 });
    expect(renewing.map((row) => row.id)).toEqual([SUB_NEAR]);
  });

  it("reads budgets filtered by period with the boolean flag the API returns", async () => {
    setOnline(false);
    installBridge({
      rows: {
        budget: [
          budgetRow({ id: BUDGET_YEAR, period: "year", rollover: 1 }),
          budgetRow(),
        ],
      },
    });

    const monthly = await api.budgets("month");
    expect(monthly.map((row) => row.id)).toEqual([BUDGET_MONTH]);
    expect(monthly[0]).toEqual({
      id: BUDGET_MONTH,
      category_id: CATEGORY_FOOD,
      period: "month",
      amount_minor: 30_000,
      currency: "EUR",
      rollover: false,
      version: 1,
      created_at: MIRROR_STAMP,
      updated_at: MIRROR_STAMP,
    });

    const yearly = await api.budgets("year");
    expect(yearly[0].rollover).toBe(true);

    expect((await api.budgets()).map((row) => row.id)).toEqual([BUDGET_MONTH, BUDGET_YEAR]);
  });

  it("reads goals with computed progress and metrics", async () => {
    setOnline(false);
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-12-28T12:00:00.000Z"));
    installBridge({
      rows: {
        goal: [goalRow()],
        account: [accountRow()],
        transaction: [transactionRow()],
      },
    });

    await expect(api.goals()).resolves.toEqual([
      {
        id: GOAL_ID,
        name: "Car",
        target_minor: 500_000,
        currency: "EUR",
        target_date: "2027-06-01",
        account_id: ACCOUNT_ID,
        priority: 100,
        progress_minor: 8_500,
        required_monthly_minor: 81_917,
        months_left: 6,
        buffer_minor: 0,
        version: 1,
        created_at: MIRROR_STAMP,
        updated_at: MIRROR_STAMP,
      },
    ]);
    vi.useRealTimers();
  });

  it("reports a clear error when the mirror was never bootstrapped", async () => {
    setOnline(false);
    const invoke = installBridge({ rows: {}, bootstrapped: false });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.accounts()).rejects.toThrow(
      "The local mirror has not been synced yet. Go online and sync once before using Fin offline.",
    );
    expect(fetchMock).not.toHaveBeenCalled();
    expect(callOf(invoke, "local_list")).toBeNull();
  });

  it("names the feature for a path that only works online", async () => {
    setOnline(false);
    const invoke = installBridge({ rows: {} });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.monthlyReport("2026-12")).rejects.toThrow(
      "Reports is only available online. Connect to the internet and try again.",
    );
    await expect(api.forecast(6)).rejects.toThrow(
      "Forecasting is only available online. Connect to the internet and try again.",
    );
    await expect(api.devices()).rejects.toThrow(
      "Device management is only available online. Connect to the internet and try again.",
    );
    await expect(api.exportData()).rejects.toThrow(
      "Data export is only available online. Connect to the internet and try again.",
    );
    await expect(api.aiStatus()).rejects.toThrow(
      "AI assistance is only available online. Connect to the internet and try again.",
    );
    await expect(
      api.login({ email: "demo@example.com", password: "secret" }),
    ).rejects.toThrow(
      "Signing in is only available online. Connect to the internet and try again.",
    );
    await expect(api.imports()).rejects.toThrow(
      "Importing is only available online. Connect to the internet and try again.",
    );
    await expect(api.budgetStatus("2026-12")).rejects.toThrow(
      "Budget status is only available online. Connect to the internet and try again.",
    );
    expect(fetchMock).not.toHaveBeenCalled();
    expect(callOf(invoke, "local_list")).toBeNull();
  });

  it("creates an account locally and returns the mirror row in the API shape", async () => {
    setOnline(false);
    const invoke = installBridge({ rows: {} });

    const created = await api.createAccount({
      name: "Everyday",
      type: "checking",
      currency: "EUR",
      opening_balance_minor: 500,
    });

    expect(created).toEqual({
      id: WRITTEN_ID,
      name: "Everyday",
      type: "checking",
      currency: "EUR",
      institution: null,
      opening_balance_minor: 500,
      archived_at: null,
      version: 1,
      created_at: MIRROR_STAMP,
      updated_at: MIRROR_STAMP,
    });
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "account",
      payload: {
        name: "Everyday",
        type: "checking",
        currency: "EUR",
        opening_balance_minor: 500,
      },
    });
    expect(callOf(invoke, "local_get")?.[1]).toEqual({
      entity: "account",
      entityId: WRITTEN_ID,
    });
  });

  it("translates the account archive flag into archived_at", async () => {
    setOnline(false);
    const invoke = installBridge(FULL_ACCOUNTS);
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-12-14T09:30:00.000Z"));

    const archived = await api.archiveAccount(ACCOUNT_ID);
    expect(callOf(invoke, "local_update")?.[1]).toEqual({
      entity: "account",
      entityId: ACCOUNT_ID,
      payload: { archived_at: "2026-12-14T09:30:00.000Z" },
    });
    expect(archived.archived_at).toBe("2026-12-14T09:30:00.000Z");

    const restored = await offlineRequest("/v1/accounts/" + ACCOUNT_ID, {
      method: "PATCH",
      body: { archived: false },
    });
    expect(callOf(invoke, "local_update")?.[1]).toEqual({
      entity: "account",
      entityId: ACCOUNT_ID,
      payload: { archived_at: null },
    });
    expect((restored as Row).archived_at).toBeNull();
  });

  it("queues the remaining creates, patches and deletes locally", async () => {
    setOnline(false);
    const invoke = installBridge({
      rows: {
        account: [accountRow()],
        category: [categoryRow(CATEGORY_FOOD, "food", "expense")],
        subscription: [subscriptionRow()],
        budget: [budgetRow()],
        goal: [goalRow()],
      },
    });

    const transaction = await api.createTransaction({
      account_id: ACCOUNT_ID,
      date: "2026-12-14",
      amount_minor: -900,
      currency: "EUR",
      counterparty: "Cafe",
    });
    expect(transaction.date).toBe("2026-12-14");
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "transaction",
      payload: {
        account_id: ACCOUNT_ID,
        date: "2026-12-14",
        amount_minor: -900,
        currency: "EUR",
        counterparty: "Cafe",
      },
    });

    await offlineRequest("/v1/categories", {
      method: "POST",
      body: { name: "Fun", kind: "expense", color: "#123456" },
    });
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "category",
      payload: { name: "Fun", kind: "expense", color: "#123456" },
    });

    const updatedSubscription = await api.updateSubscription(SUB_NEAR, { status: "cancelled" });
    expect(updatedSubscription.status).toBe("cancelled");
    expect(callOf(invoke, "local_update")?.[1]).toEqual({
      entity: "subscription",
      entityId: SUB_NEAR,
      payload: { status: "cancelled" },
    });

    await expect(api.deleteSubscription(SUB_NEAR)).resolves.toBeUndefined();
    expect(callOf(invoke, "local_delete")?.[1]).toEqual({
      entity: "subscription",
      entityId: SUB_NEAR,
    });

    const budget = await api.createBudget({
      category_id: CATEGORY_FOOD,
      period: "month",
      amount_minor: 20_000,
      currency: "EUR",
      rollover: true,
    });
    expect(budget.rollover).toBe(true);
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "budget",
      payload: {
        category_id: CATEGORY_FOOD,
        period: "month",
        amount_minor: 20_000,
        currency: "EUR",
        rollover: true,
      },
    });

    await api.updateBudget(BUDGET_MONTH, { amount_minor: 35_000 });
    expect(callOf(invoke, "local_update")?.[1]).toEqual({
      entity: "budget",
      entityId: BUDGET_MONTH,
      payload: { amount_minor: 35_000 },
    });

    await expect(api.deleteBudget(BUDGET_MONTH)).resolves.toBeUndefined();
    expect(callOf(invoke, "local_delete")?.[1]).toEqual({
      entity: "budget",
      entityId: BUDGET_MONTH,
    });

    const goal = await api.createGoal({
      name: "Bike",
      target_minor: 100_000,
      currency: "EUR",
      target_date: "2027-01-01",
      account_id: null,
    });
    expect(goal.progress_minor).toBe(0);
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "goal",
      payload: {
        name: "Bike",
        target_minor: 100_000,
        currency: "EUR",
        target_date: "2027-01-01",
        account_id: null,
      },
    });

    await api.updateGoal(GOAL_ID, { target_minor: 600_000 });
    expect(callOf(invoke, "local_update")?.[1]).toEqual({
      entity: "goal",
      entityId: GOAL_ID,
      payload: { target_minor: 600_000 },
    });

    await expect(api.deleteGoal(GOAL_ID)).resolves.toBeUndefined();
    expect(callOf(invoke, "local_delete")?.[1]).toEqual({
      entity: "goal",
      entityId: GOAL_ID,
    });
  });

  it("rejects a field the offline writer does not understand", async () => {
    setOnline(false);
    const invoke = installBridge(FULL_ACCOUNTS);

    await expect(
      offlineRequest("/v1/accounts/" + ACCOUNT_ID, {
        method: "PATCH",
        body: { nickname: "cash" },
      }),
    ).rejects.toThrow(
      'The offline writer does not support the "nickname" field for accounts.',
    );
    expect(callOf(invoke, "local_update")).toBeNull();

    await expect(
      offlineRequest("/v1/accounts", {
        method: "POST",
        body: { name: "Cash", type: "cash", currency: "EUR", archived: true },
      }),
    ).rejects.toThrow('The offline writer does not support the "archived" field for accounts.');
    expect(callOf(invoke, "local_create")).toBeNull();
  });

  it("edits and deletes transactions through the offline writer", async () => {
    setOnline(false);
    const invoke = installBridge({ rows: { transaction: [transactionRow()] } });

    const updated = await offlineRequest("/v1/transactions/" + TX_OLD, {
      method: "PATCH",
      body: { notes: "hello" },
    });
    expect(updated).toMatchObject({ id: TX_OLD, notes: "hello", version: 2, transfer_id: null });
    expect(callOf(invoke, "local_update")?.[1]).toEqual({
      entity: "transaction",
      entityId: TX_OLD,
      payload: { notes: "hello" },
    });

    await expect(
      offlineRequest("/v1/transactions/" + TX_OLD, { method: "DELETE" }),
    ).resolves.toBeUndefined();
    expect(callOf(invoke, "local_delete")?.[1]).toEqual({
      entity: "transaction",
      entityId: TX_OLD,
    });
  });

  it("rejects an offline write path it does not map", async () => {
    setOnline(false);
    const invoke = installBridge({ rows: { transaction: [transactionRow()] } });

    await expect(
      offlineRequest("/v1/subscriptions/detect", { method: "POST" }),
    ).rejects.toThrow(
      "Subscription detection is only available online. Connect to the internet and try again.",
    );
    await expect(
      offlineRequest("/v1/transfers", { method: "POST", body: {} }),
    ).rejects.toThrow(
      "Sending transfers is only available online. Connect to the internet and try again.",
    );
    await expect(offlineRequest("/v1/planning/allocation", {})).rejects.toThrow(
      "Planning is only available online. Connect to the internet and try again.",
    );
    expect(callOf(invoke, "local_update")).toBeNull();
    expect(callOf(invoke, "local_delete")).toBeNull();
  });

describe("local profile routing", () => {
  beforeEach(() => {
    setOnline(true);
    delete window.__TAURI__;
    resetLocalMode();
    setLocalFallback(false);
  });

  afterEach(() => {
    restoreConnection();
    delete window.__TAURI__;
    resetLocalMode();
    setLocalFallback(false);
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it("serves the mirror online without a bootstrap when the profile is local", async () => {
    const invoke = installBridge({
      ...FULL_ACCOUNTS,
      bootstrapped: false,
      profile: { mode: "local" },
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    const accounts = await api.accounts();
    expect(accounts.map((row) => row.id)).toEqual([ACCOUNT_ID, ARCHIVED_ID]);
    expect(fetchMock).not.toHaveBeenCalled();
    expect(callOf(invoke, "local_list")?.[1]).toEqual({
      entity: "account",
      limit: 500,
      offset: 0,
    });
  });

  it("serves local AI status, providers and ask without HTTP in a local profile", async () => {
    localStorage.clear();
    const secrets = new Map<string, string>();
    const invoke = installBridge({
      rows: { account: [accountRow()] },
      profile: { mode: "local" },
      aiSecrets: secrets,
      aiProbe: () => "gpt-4.1-mini responded",
      aiChat: async (request) => ({
        provider: request.provider,
        model: request.model,
        text: JSON.stringify({
          answer: "Draft ready",
          insufficient_data: false,
          citations: { transaction_ids: [], aggregate_ids: [] },
          proposed_actions: [],
        }),
        usage: { input_tokens: 3, output_tokens: 2, total_tokens: 5 },
        finish_reason: "stop",
      }),
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.aiStatus()).resolves.toEqual({
      available: false,
      providers: 0,
      master_key: true,
      local: true,
    });
    const openai = await api.createAIProvider({
      provider: "openai",
      model: "gpt-4.1-mini",
      api_key: "sk-secret",
      enabled: true,
    });
    expect(openai.id).toMatch(/^local-/);
    expect(secrets.get(openai.id)).toBe("sk-secret");
    expect(callOf(invoke, "local_ai_save_secret")?.[1]).toEqual({
      providerId: openai.id,
      apiKey: "sk-secret",
    });
    expect(localStorage.getItem(`fin:local-ai-providers:profile-1`) ?? "").not.toContain(
      "sk-secret",
    );

    await expect(api.testAIProvider(openai.id)).resolves.toEqual({
      provider: "openai",
      ok: true,
      message: "gpt-4.1-mini responded",
    });
    expect(callOf(invoke, "local_ai_probe")?.[1]).toEqual({
      providerId: openai.id,
      provider: "openai",
      model: "gpt-4.1-mini",
      baseUrl: null,
    });

    const mock = await api.createAIProvider({
      provider: "mock",
      model: "mock",
      enabled: true,
    });
    await expect(api.aiStatus()).resolves.toMatchObject({
      available: true,
      providers: 2,
      local: true,
    });
    await expect(api.aiProviders()).resolves.toHaveLength(2);
    const answer = await api.askAI({ question: "What is this?", provider_id: mock.id });
    expect(answer).toMatchObject({
      answer: "(mock) What is this?",
      provider: "mock",
      proposed_actions: [],
    });

    await api.updateAIProvider(openai.id, { enabled: false });
    await api.deleteAIProvider(mock.id);
    await expect(api.aiProviders()).resolves.toHaveLength(1);
    await expect(api.aiStatus()).resolves.toMatchObject({
      available: false,
      providers: 0,
    });
    await api.deleteAIProvider(openai.id);
    expect(callOf(invoke, "local_ai_delete_secret")?.[1]).toEqual({
      providerId: openai.id,
    });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("keeps the HTTP client online when the profile is a server profile", async () => {
    const invoke = installBridge({ rows: {}, profile: { mode: "server" } });
    const fetchMock = vi.fn(async () => new Response(JSON.stringify([])));
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.accounts()).resolves.toEqual([]);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(callOf(invoke, "local_list")).toBeNull();
  });

  it("keeps the offline mirror and its bootstrap check for a server profile", async () => {
    setOnline(false);
    const invoke = installBridge({
      rows: { account: [accountRow()] },
      bootstrapped: false,
      profile: { mode: "server" },
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.accounts()).rejects.toThrow(
      "The local mirror has not been synced yet. Go online and sync once before using Fin offline.",
    );
    expect(fetchMock).not.toHaveBeenCalled();
    expect(callOf(invoke, "local_list")).toBeNull();
  });

  it("computes balances from the mirror in local mode", async () => {
    installBridge({
      rows: {
        account: [
          accountRow(),
          accountRow({
            id: ARCHIVED_ID,
            name: "Old card",
            type: "credit_card",
            archived_at: "2026-11-30T00:00:00.000Z",
            created_at: "2026-11-01T08:00:00.000Z",
          }),
        ],
        transaction: [
          transactionRow({ id: TX_OLD, amount_minor: -1_500 }),
          transactionRow({ id: TX_SAME_DAY, account_id: ARCHIVED_ID, amount_minor: -500 }),
        ],
      },
      profile: { mode: "local" },
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.accountBalances()).resolves.toEqual([
      {
        account_id: ACCOUNT_ID,
        name: "Everyday",
        currency: "EUR",
        balance_minor: 8_500,
      },
    ]);
    await expect(api.accountBalances(true)).resolves.toEqual([
      {
        account_id: ARCHIVED_ID,
        name: "Old card",
        currency: "EUR",
        balance_minor: 9_500,
      },
      {
        account_id: ACCOUNT_ID,
        name: "Everyday",
        currency: "EUR",
        balance_minor: 8_500,
      },
    ]);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("computes the monthly report and budget status from the mirror in local mode", async () => {
    installBridge({
      rows: {
        account: [accountRow({ opening_balance_minor: 10_000 })],
        category: [
          categoryRow(CATEGORY_FOOD, "Groceries", "expense"),
          categoryRow(CATEGORY_SALARY, "Salary", "income"),
        ],
        transaction: [
          transactionRow({
            id: TX_OLD,
            date: "2026-12-02",
            amount_minor: -1_500,
            category_id: CATEGORY_FOOD,
            counterparty: null,
          }),
          transactionRow({
            id: TX_SAME_DAY,
            date: "2026-12-03",
            amount_minor: 5_000,
            category_id: CATEGORY_SALARY,
            counterparty: "Employer",
          }),
          transactionRow({
            id: TX_RECENT,
            date: "2026-12-04",
            amount_minor: -1_000,
            currency: "USD",
            counterparty: "Amazon",
          }),
          transactionRow({ id: "0194f0a0-0000-7000-8000-0000000000a9", date: "2025-12-31", amount_minor: -9_999 }),
        ],
        subscriptions: [],
        budget: [budgetRow({ amount_minor: 3_000, category_id: CATEGORY_FOOD })],
      },
      profile: { mode: "local" },
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    const report = await api.monthlyReport("2026-12");
    expect(report).toEqual({
      month: "2026-12",
      currency: "EUR",
      income_minor: 5_000,
      expenses_minor: 1_500,
      net_minor: 3_500,
      top_categories: [
        { category_id: CATEGORY_FOOD, name: "Groceries", amount_minor: 1_500 },
      ],
      top_counterparties: [{ counterparty: "Unknown", amount_minor: 1_500 }],
      subscriptions: { count: 0, monthly_minor: 0 },
      budget_variance: [
        {
          budget_id: BUDGET_MONTH,
          category_id: CATEGORY_FOOD,
          category_name: "Groceries",
          currency: "EUR",
          period: "month",
          window_start: "2026-12-01",
          window_end: "2027-01-01",
          amount_minor: 3_000,
          spent_minor: 1_500,
          remaining_minor: 1_500,
          percent: 50,
          alert: "ok",
          converted_transactions: 0,
          excluded_transactions: 1,
          applied_rates: [],
        },
      ],
      excluded_transactions: 1,
      note: "Only EUR transactions are included; 1 transactions in other currencies are excluded because no FX rate applies.",
      converted_transactions: 0,
      applied_rates: [],
    });

    const status = await api.budgetStatus("2026-12");
    expect(status).toHaveLength(1);
    expect(status[0].spent_minor).toBe(1_500);
    expect(status[0].alert).toBe("ok");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("reads FX rates from the mirror and queues create, update and delete locally", async () => {
    const invoke = installBridge({
      rows: {
        fx_rate: [
          fxRateRow({
            id: "0194f0a0-0000-7000-8000-0000000000e3",
            rate_date: "2026-12-02",
            rate_micros: 950_000,
            created_at: "2026-12-02T08:00:00.000Z",
          }),
          fxRateRow(),
        ],
      },
      profile: { mode: "local" },
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.fxRates()).resolves.toEqual([
      {
        id: FX_RATE_ID,
        from_currency: "USD",
        to_currency: "EUR",
        rate_date: "2026-12-01",
        rate_micros: 900_000,
        source: "manual",
        version: 1,
        created_at: MIRROR_STAMP,
        updated_at: MIRROR_STAMP,
      },
      {
        id: "0194f0a0-0000-7000-8000-0000000000e3",
        from_currency: "USD",
        to_currency: "EUR",
        rate_date: "2026-12-02",
        rate_micros: 950_000,
        source: "manual",
        version: 1,
        created_at: "2026-12-02T08:00:00.000Z",
        updated_at: MIRROR_STAMP,
      },
    ]);

    const created = await api.createFxRate({
      from_currency: "EUR",
      to_currency: "GBP",
      rate_date: "2026-12-03",
      rate_micros: 1_250_000,
      source: "open.er-api.com",
    });
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "fx_rate",
      payload: {
        from_currency: "EUR",
        to_currency: "GBP",
        rate_date: "2026-12-03",
        rate_micros: 1_250_000,
        source: "open.er-api.com",
      },
    });
    expect(created).toEqual({
      id: WRITTEN_ID,
      from_currency: "EUR",
      to_currency: "GBP",
      rate_date: "2026-12-03",
      rate_micros: 1_250_000,
      source: "open.er-api.com",
      version: 1,
      created_at: MIRROR_STAMP,
      updated_at: MIRROR_STAMP,
    });

    const updated = await api.updateFxRate(FX_RATE_ID, {
      rate_micros: 925_000,
      source: "online",
    });
    expect(callOf(invoke, "local_update")?.[1]).toEqual({
      entity: "fx_rate",
      entityId: FX_RATE_ID,
      payload: { rate_micros: 925_000, source: "online" },
    });
    expect(updated.rate_micros).toBe(925_000);
    expect(updated.source).toBe("online");
    expect(updated.version).toBe(2);

    await expect(api.deleteFxRate(FX_RATE_ID)).resolves.toBeUndefined();
    expect(callOf(invoke, "local_delete")?.[1]).toEqual({
      entity: "fx_rate",
      entityId: FX_RATE_ID,
    });

    await expect(
      offlineRequest("/v1/fx-rates", {
        method: "POST",
        body: {
          from_currency: "USD",
          to_currency: "EUR",
          rate_date: "2026-12-01",
          rate_micros: 900_000,
          extra: true,
        },
      }),
    ).rejects.toThrow('The offline writer does not support the "extra" field for fx rates.');
    await expect(offlineRequest("/v1/fx-rates?month=2026-12", {})).rejects.toThrow(
      'The offline reader does not support the "month" filter.',
    );
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("converts local reports and budget status with mirrored FX rates", async () => {
    installBridge({
      rows: {
        fx_rate: [
          fxRateRow(),
          fxRateRow({
            id: "0194f0a0-0000-7000-8000-0000000000e4",
            from_currency: "EUR",
            to_currency: "GBP",
            rate_date: "2026-12-01",
            rate_micros: 1_250_000,
          }),
        ],
        category: [categoryRow(CATEGORY_FOOD, "Groceries", "expense")],
        transaction: [
          transactionRow({
            id: TX_OLD,
            date: "2026-12-02",
            amount_minor: -1_000,
            currency: "USD",
            category_id: CATEGORY_FOOD,
          }),
          transactionRow({
            id: TX_SAME_DAY,
            date: "2026-12-03",
            amount_minor: -2_000,
            currency: "GBP",
            category_id: CATEGORY_FOOD,
          }),
          transactionRow({
            id: TX_RECENT,
            date: "2026-12-04",
            amount_minor: -500,
            currency: "JPY",
            category_id: CATEGORY_FOOD,
          }),
          transactionRow({
            id: "0194f0a0-0000-7000-8000-0000000000a9",
            date: "2026-12-05",
            amount_minor: -1_500,
            currency: "EUR",
            category_id: CATEGORY_FOOD,
          }),
        ],
        budget: [budgetRow({ amount_minor: 5_000, category_id: CATEGORY_FOOD })],
      },
      profile: { mode: "local", base_currency: "EUR" },
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    const expectedBudget = {
      budget_id: BUDGET_MONTH,
      category_id: CATEGORY_FOOD,
      category_name: "Groceries",
      currency: "EUR",
      period: "month",
      window_start: "2026-12-01",
      window_end: "2027-01-01",
      amount_minor: 5_000,
      spent_minor: 4_000,
      remaining_minor: 1_000,
      percent: 80,
      alert: "warning",
      converted_transactions: 2,
      excluded_transactions: 1,
      applied_rates: [
        {
          from_currency: "EUR",
          to_currency: "GBP",
          rate_date: "2026-12-01",
          rate_micros: 1_250_000,
          reciprocal: true,
        },
        {
          from_currency: "USD",
          to_currency: "EUR",
          rate_date: "2026-12-01",
          rate_micros: 900_000,
          reciprocal: false,
        },
      ],
    };

    const report = await api.monthlyReport("2026-12");
    expect(report).toEqual({
      month: "2026-12",
      currency: "EUR",
      income_minor: 0,
      expenses_minor: 4_000,
      net_minor: -4_000,
      top_categories: [
        { category_id: CATEGORY_FOOD, name: "Groceries", amount_minor: 4_000 },
      ],
      top_counterparties: [{ counterparty: "Mercadona", amount_minor: 4_000 }],
      subscriptions: { count: 0, monthly_minor: 0 },
      budget_variance: [expectedBudget],
      excluded_transactions: 1,
      note: "Converted 2 transactions to EUR using FX rates; 1 transactions in other currencies are excluded because no FX rate applies.",
      converted_transactions: 2,
      applied_rates: [
        {
          from_currency: "EUR",
          to_currency: "GBP",
          rate_date: "2026-12-01",
          rate_micros: 1_250_000,
          reciprocal: true,
        },
        {
          from_currency: "USD",
          to_currency: "EUR",
          rate_date: "2026-12-01",
          rate_micros: 900_000,
          reciprocal: false,
        },
      ],
    });

    const status = await api.budgetStatus("2026-12");
    expect(status).toEqual([expectedBudget]);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("reads every row of a mirror larger than one page", async () => {
    const transactions = Array.from({ length: 600 }, (_, index) =>
      transactionRow({
        id: "0194f0a0-0000-7000-8000-" + String(index).padStart(12, "0"),
        date: "2026-12-" + String((index % 28) + 1).padStart(2, "0"),
        amount_minor: index % 2 === 0 ? -200 : 1_000,
        counterparty: index % 2 === 0 ? "Shop" : "Employer",
        category_id: null,
      }),
    );
    const invoke = installBridge({
      rows: { account: [accountRow()], transaction: transactions },
      profile: { mode: "local" },
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    const report = await api.monthlyReport("2026-12");
    expect(report.income_minor).toBe(300_000);
    expect(report.expenses_minor).toBe(60_000);
    expect(report.excluded_transactions).toBe(0);

    await expect(api.accountBalances()).resolves.toEqual([
      {
        account_id: ACCOUNT_ID,
        name: "Everyday",
        currency: "EUR",
        balance_minor: 250_000,
      },
    ]);

    const all = await fetchAllTransactions();
    expect(all.items).toHaveLength(600);
    expect(all.truncated).toBe(false);

    const offsets = invoke.mock.calls
      .filter(([name]) => name === "local_list")
      .map(([, args]) => args?.offset);
    expect(offsets).toContain(500);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("honours the requested currency and rejects inputs the API rejects", async () => {
    installBridge({
      rows: {
        transaction: [
          transactionRow({ id: TX_OLD, amount_minor: -1_000, currency: "USD" }),
          transactionRow({ id: TX_RECENT, amount_minor: -2_000, currency: "EUR" }),
        ],
      },
      profile: { mode: "local", base_currency: "USD" },
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    const usd = await api.monthlyReport("2026-12");
    expect(usd.currency).toBe("USD");
    expect(usd.expenses_minor).toBe(1_000);
    expect(usd.excluded_transactions).toBe(1);

    const eur = await api.monthlyReport("2026-12", "eur");
    expect(eur.currency).toBe("EUR");
    expect(eur.expenses_minor).toBe(2_000);

    await expect(api.monthlyReport("2026-13")).rejects.toThrow(
      "month must use YYYY-MM between 1900-01 and 2100-12",
    );
    await expect(api.monthlyReport("2026-12", "TOOLONGCODE1")).rejects.toThrow(
      "currency must be a 3-10 character uppercase code",
    );
    await expect(api.budgetStatus("2026-12", "day" as never)).rejects.toThrow(
      "period must be week, month, quarter or year",
    );
    expect(fetchMock).not.toHaveBeenCalled();
  });

  async function state_delete(invoke: InvokeMock, entityId: string) {
    await expect(
      offlineRequest("/v1/accounts/" + entityId, { method: "DELETE" }),
    ).resolves.toBeUndefined();
    expect(callOf(invoke, "local_delete")?.[1]).toEqual({
      entity: "account",
      entityId,
    });
  }

  it("accepts a local write without a bootstrap and never calls the API", async () => {
    const invoke = installBridge({ rows: {}, bootstrapped: false, profile: { mode: "local" } });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    const created = await api.createAccount({
      name: "Cash",
      type: "cash",
      currency: "EUR",
    });
    expect(created).toMatchObject({ name: "Cash", type: "cash", currency: "EUR", version: 1 });
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "account",
      payload: { name: "Cash", type: "cash", currency: "EUR" },
    });
    expect(fetchMock).not.toHaveBeenCalled();

    await state_delete(invoke, created.id);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("serves the mirror online without a bootstrap when the server fallback is active", async () => {
    setOnline(true);
    const invoke = installBridge({
      rows: { account: [accountRow()] },
      bootstrapped: false,
      profile: { mode: "server" },
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    setLocalFallback(true);
    expect(localFallbackActive()).toBe(true);
    await expect(api.accounts()).resolves.toHaveLength(1);
    expect(fetchMock).not.toHaveBeenCalled();
    expect(callOf(invoke, "local_list")?.[1]).toMatchObject({ entity: "account" });

    setLocalFallback(false);
    fetchMock.mockResolvedValue(new Response(JSON.stringify([])));
    await expect(api.accounts()).resolves.toEqual([]);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("computes the local aggregates from the mirror in fallback mode", async () => {
    setOnline(true);
    installBridge({
      rows: {
        account: [accountRow({ opening_balance_minor: 10_000 })],
        category: [categoryRow(CATEGORY_FOOD, "Groceries", "expense")],
        transaction: [
          transactionRow({
            id: TX_OLD,
            date: "2026-12-02",
            amount_minor: -1_500,
            category_id: CATEGORY_FOOD,
          }),
          transactionRow({
            id: TX_RECENT,
            date: "2026-12-03",
            amount_minor: 4_000,
            category_id: null,
          }),
        ],
        budget: [budgetRow({ amount_minor: 3_000, category_id: CATEGORY_FOOD })],
      },
      profile: { mode: "server" },
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    setLocalFallback(true);
    const report = await api.monthlyReport("2026-12");
    expect(report.currency).toBe("EUR");
    expect(report.income_minor).toBe(4_000);
    expect(report.expenses_minor).toBe(1_500);
    expect(report.budget_variance).toHaveLength(1);

    await expect(api.accountBalances()).resolves.toEqual([
      {
        account_id: ACCOUNT_ID,
        name: "Everyday",
        currency: "EUR",
        balance_minor: 12_500,
      },
    ]);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("keeps an online-only message in fallback mode", async () => {
    setOnline(true);
    installBridge({ rows: {}, profile: { mode: "server" } });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    setLocalFallback(true);
    await expect(api.forecast(6)).rejects.toThrow(
      "Forecasting is only available online. Connect to the internet and try again.",
    );
    await expect(api.me()).rejects.toThrow(
      "Account settings is only available online. Connect to the internet and try again.",
    );
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("answers unavailable features in a device-only profile without asking for a server", async () => {
    const invoke = installBridge({ rows: {}, profile: { mode: "local" } });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.forecast(6)).rejects.toThrow(
      "Forecasting is not available in a device-only profile yet.",
    );
    await expect(api.imports()).rejects.toThrow(
      "Importing is not available in a device-only profile yet.",
    );
    await expect(api.exportData()).rejects.toThrow(
      "Data export is not available in a device-only profile yet.",
    );
    await expect(api.devices()).rejects.toThrow(
      "Device management is not available in a device-only profile yet.",
    );
    await expect(api.me()).rejects.toThrow(
      "Account settings is not available in a device-only profile yet.",
    );
    await expect(api.detectSubscriptions()).rejects.toThrow(
      "Subscription detection is not available in a device-only profile yet.",
    );
    expect(fetchMock).not.toHaveBeenCalled();
    expect(callOf(invoke, "local_list")).toBeNull();
  });
});});

describe("offline writer parity with the current API schema", () => {
  afterEach(() => {
    restoreConnection();
    resetLocalMode();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it("writes wide-currency accounts, weekly budgets, category buckets and goal priority", async () => {
    setOnline(false);
    const invoke = installBridge({ rows: {} });

    await offlineRequest("/v1/accounts", {
      method: "POST",
      body: { name: "Fondo", type: "savings", currency: "USDC", opening_balance_minor: 100 },
    });
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "account",
      payload: { name: "Fondo", type: "savings", currency: "USDC", opening_balance_minor: 100 },
    });

    await offlineRequest("/v1/budgets", {
      method: "POST",
      body: { category_id: null, period: "week", amount_minor: 1200, currency: "USDC", rollover: false },
    });
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "budget",
      payload: { category_id: null, period: "week", amount_minor: 1200, currency: "USDC", rollover: false },
    });

    await offlineRequest("/v1/categories", {
      method: "POST",
      body: { name: "Ocio", kind: "expense", bucket: "wants" },
    });
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "category",
      payload: { name: "Ocio", kind: "expense", bucket: "wants" },
    });

    await offlineRequest("/v1/goals", {
      method: "POST",
      body: {
        name: "Meta",
        target_minor: 100_000,
        currency: "USDC",
        target_date: "2027-06-01",
        account_id: null,
        priority: 5,
      },
    });
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "goal",
      payload: {
        name: "Meta",
        target_minor: 100_000,
        currency: "USDC",
        target_date: "2027-06-01",
        account_id: null,
        priority: 5,
      },
    });
  });

  it("returns the created goal with computed metrics", async () => {
    setOnline(false);
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-12-28T12:00:00.000Z"));
    installBridge({
      rows: { account: [accountRow()], transaction: [transactionRow()] },
      profile: { mode: "local" },
    });

    const created = await api.createGoal({
      name: "Meta",
      target_minor: 100_000,
      currency: "EUR",
      target_date: "2027-06-01",
      account_id: ACCOUNT_ID,
    });
    expect(created).toMatchObject({
      name: "Meta",
      progress_minor: 8_500,
      months_left: 6,
      required_monthly_minor: 15_250,
      buffer_minor: 0,
    });
  });

  it("surfaces a native rejection string instead of a generic connection error", async () => {
    setOnline(true);
    const invoke = installBridge({
      rows: { account: [accountRow()] },
      profile: { mode: "local" },
    });
    resetLocalMode();
    await api.accounts();
    invoke.mockImplementationOnce(async () => {
      throw "local store error: sqlite error: CHECK constraint failed: length(currency) = 3";
    });
    await expect(
      api.createAccount({ name: "X", type: "checking", currency: "USDC" }),
    ).rejects.toThrow("CHECK constraint failed: length(currency) = 3");
  });
});

describe("offline recurring items and budget suggestions", () => {
  afterEach(() => {
    restoreConnection();
    resetLocalMode();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it("creates and updates a recurring income subscription with direction", async () => {
    setOnline(false);
    const invoke = installBridge({ rows: {} });

    await offlineRequest("/v1/subscriptions", {
      method: "POST",
      body: {
        merchant: "Sueldo",
        amount_minor: 50_000,
        currency: "USDC",
        cadence: "monthly",
        next_renewal: "2027-01-01",
        status: "confirmed",
        confidence: 100,
        direction: "income",
      },
    });
    expect(callOf(invoke, "local_create")?.[1]).toEqual({
      entity: "subscription",
      payload: {
        merchant: "Sueldo",
        amount_minor: 50_000,
        currency: "USDC",
        cadence: "monthly",
        next_renewal: "2027-01-01",
        status: "confirmed",
        confidence: 100,
        direction: "income",
      },
    });

    const list = await api.subscriptions();
    expect(list).toHaveLength(1);
    expect(list[0]).toMatchObject({
      merchant: "Sueldo",
      direction: "income",
      currency: "USDC",
      amount_minor: 50_000,
    });

    await api.updateSubscription(list[0].id, { direction: "expense", amount_minor: 42_000 });
    expect(callOf(invoke, "local_update")?.[1]).toEqual({
      entity: "subscription",
      entityId: WRITTEN_ID,
      payload: { direction: "expense", amount_minor: 42_000 },
    });
  });

  it("computes local budget suggestions from the last months", async () => {
    setOnline(false);
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-12-15T12:00:00.000Z"));
    installBridge({
      profile: { mode: "local", base_currency: "USD" },
      rows: {
        category: [
          categoryRow(CATEGORY_FOOD, "Food", "expense"),
          categoryRow(CATEGORY_RENT, "Rent", "expense"),
        ],
        transaction: [
          transactionRow({ id: "tx-1", date: "2026-12-05", amount_minor: -6_000, currency: "USD" }),
          transactionRow({ id: "tx-2", date: "2026-11-05", amount_minor: -3_000, currency: "USD" }),
          transactionRow({ id: "tx-3", date: "2026-10-05", amount_minor: -3_000, currency: "USD" }),
          transactionRow({
            id: "tx-4",
            date: "2026-12-08",
            amount_minor: -2_500,
            currency: "USD",
            category_id: CATEGORY_RENT,
          }),
          transactionRow({
            id: "tx-5",
            date: "2026-12-09",
            amount_minor: -9_999,
            currency: "USD",
            transfer_id: "transfer-1",
          }),
          transactionRow({ id: "tx-6", date: "2026-12-09", amount_minor: 50_000, currency: "USD" }),
          transactionRow({ id: "tx-7", date: "2026-12-09", amount_minor: -7_777, currency: "EUR" }),
        ],
        budget: [
          budgetRow({
            id: BUDGET_MONTH,
            category_id: CATEGORY_RENT,
            currency: "USD",
            period: "month",
          }),
        ],
      },
    });
    resetLocalMode();

    const suggestions = await api.budgetSuggestions(3);
    expect(suggestions).toEqual([
      {
        category_id: CATEGORY_FOOD,
        category_name: "Food",
        currency: "USD",
        months_considered: 3,
        months_with_spending: 3,
        average_minor: 4_000,
        suggested_amount_minor: 4_000,
        existing_budget_id: null,
      },
      {
        category_id: CATEGORY_RENT,
        category_name: "Rent",
        currency: "USD",
        months_considered: 3,
        months_with_spending: 1,
        average_minor: 833,
        suggested_amount_minor: 900,
        existing_budget_id: BUDGET_MONTH,
      },
    ]);
  });
});
