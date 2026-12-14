import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { api } from "./api";
import { offlineActive, offlineRequest } from "./offline";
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

function categoryRow(id: string, name: string, kind: string): Row {
  return {
    id,
    parent_id: null,
    name,
    kind,
    color: null,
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
      case "local_list":
        return rows.filter((row) => row.deleted_at == null);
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
    expect(invoke).not.toHaveBeenCalled();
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
    expect(callOf(invoke, "local_list")?.[1]).toEqual({ entity: "account" });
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

  it("reads goals with the progress field the API always returns", async () => {
    setOnline(false);
    installBridge({ rows: { goal: [goalRow()] } });

    await expect(api.goals()).resolves.toEqual([
      {
        id: GOAL_ID,
        name: "Car",
        target_minor: 500_000,
        currency: "EUR",
        target_date: "2027-06-01",
        account_id: ACCOUNT_ID,
        progress_minor: 0,
        version: 1,
        created_at: MIRROR_STAMP,
        updated_at: MIRROR_STAMP,
      },
    ]);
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

  it("rejects an offline write path it does not map", async () => {
    setOnline(false);
    const invoke = installBridge({ rows: { transaction: [transactionRow()] } });

    await expect(
      offlineRequest("/v1/transactions/" + TX_OLD, {
        method: "PATCH",
        body: { notes: "hello" },
      }),
    ).rejects.toThrow("Editing a transaction is not available offline.");
    await expect(
      offlineRequest("/v1/subscriptions/detect", { method: "POST" }),
    ).rejects.toThrow(
      "Subscription detection is only available online. Connect to the internet and try again.",
    );
    expect(callOf(invoke, "local_update")).toBeNull();
    expect(callOf(invoke, "local_delete")).toBeNull();
  });
});
