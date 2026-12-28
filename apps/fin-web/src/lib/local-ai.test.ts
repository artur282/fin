import { beforeEach, describe, expect, it, vi } from "vitest";

import type { NativeProfile } from "./native";
import { currentMonthIso } from "./reports";
import { formatMinor } from "./money";
import type { Account, AIAskInput, AIAskResponse, AIProvider, Transaction } from "./types";

const mocks = vi.hoisted(() => ({
  save: vi.fn(),
  remove: vi.fn(),
  chat: vi.fn(),
  probe: vi.fn(),
}));

vi.mock("./native", () => ({
  nativeAiSaveSecret: mocks.save,
  nativeAiDeleteSecret: mocks.remove,
  nativeAiChat: mocks.chat,
  nativeAiProbe: mocks.probe,
  nativeErrorMessage: (error: unknown) =>
    typeof error === "string"
      ? error
      : error instanceof Error
        ? error.message
        : "The desktop command failed. Try again.",
}));

import { handleLocalAiRequest, type LocalAiRead } from "./local-ai";

const profile: NativeProfile = {
  mode: "local",
  profileId: "profile-1",
  baseCurrency: "EUR",
  createdAt: "2026-12-01T00:00:00Z",
};

const account: Account = {
  id: "account-1",
  name: "Checking",
  type: "checking",
  currency: "EUR",
  institution: null,
  opening_balance_minor: 0,
  archived_at: null,
  version: 1,
  created_at: "2026-12-01T00:00:00Z",
  updated_at: "2026-12-01T00:00:00Z",
};

const archivedAccount: Account = {
  ...account,
  id: "archived-1",
  name: "Old",
  archived_at: "2026-12-02T00:00:00Z",
};

const transaction: Transaction = {
  id: "tx-1",
  account_id: "account-1",
  date: "2026-12-24",
  amount_minor: -1200,
  currency: "EUR",
  counterparty: "Bodega",
  description: "Compra semanal",
  category_id: "cat-1",
  notes: null,
  source: "manual",
  external_id: null,
  version: 1,
  created_at: "2026-12-24T00:00:00Z",
  updated_at: "2026-12-24T00:00:00Z",
};

const month = currentMonthIso();

const read: LocalAiRead = async (path) => {
  if (path.startsWith("/v1/accounts/balances")) {
    return [
      {
        account_id: "account-1",
        name: "Checking",
        currency: "EUR",
        balance_minor: 12_500,
      },
    ];
  }
  if (path.startsWith("/v1/accounts")) {
    return [account, archivedAccount];
  }
  if (path.startsWith("/v1/categories")) {
    return [
      { id: "cat-1", name: "Food", kind: "expense", parent_id: null, color: null, version: 1, created_at: "2026-12-01T00:00:00Z", updated_at: "2026-12-01T00:00:00Z" },
      { id: "cat-2", name: "Salary", kind: "income", parent_id: null, color: null, version: 1, created_at: "2026-12-01T00:00:00Z", updated_at: "2026-12-01T00:00:00Z" },
    ];
  }
  if (path.startsWith("/v1/transactions")) {
    return { items: [transaction], next_cursor: null };
  }
  if (path.startsWith("/v1/reports/monthly")) {
    return {
      month,
      currency: "EUR",
      income_minor: 50_000,
      expenses_minor: 1_200,
      net_minor: 48_800,
      top_categories: [],
      top_counterparties: [],
      subscriptions: { count: 0, monthly_minor: 0 },
      budget_variance: [],
      excluded_transactions: 0,
      note: "",
      converted_transactions: 0,
      applied_rates: [],
    };
  }
  if (path.startsWith("/v1/budgets/status")) {
    return [
      {
        budget_id: "budget-1",
        category_id: "cat-1",
        category_name: "Food",
        currency: "EUR",
        period: "month",
        window_start: `${month}-01`,
        window_end: `${month}-28`,
        amount_minor: 30_000,
        spent_minor: 1_200,
        remaining_minor: 28_800,
        percent: 4,
        alert: "ok",
        converted_transactions: 0,
        excluded_transactions: 0,
        applied_rates: [],
      },
    ];
  }
  if (path.startsWith("/v1/subscriptions")) {
    return [];
  }
  if (path.startsWith("/v1/goals")) {
    return [
      {
        id: "goal-1",
        name: "Trip",
        target_minor: 100_000,
        currency: "EUR",
        target_date: "2027-06-01",
        account_id: "account-1",
        progress_minor: 0,
        version: 1,
        created_at: "2026-12-01T00:00:00Z",
        updated_at: "2026-12-01T00:00:00Z",
      },
    ];
  }
  if (path.startsWith("/v1/fx-rates")) {
    return [
      {
        id: "fx-1",
        from_currency: "USD",
        to_currency: "EUR",
        rate_date: "2026-12-01",
        rate_micros: 900_000,
        source: "manual",
        version: 1,
        created_at: "2026-12-01T00:00:00Z",
        updated_at: "2026-12-01T00:00:00Z",
      },
    ];
  }
  throw new Error("unexpected read " + path);
};

function call(
  pathname: string,
  method: string,
  body?: unknown,
): Promise<unknown> {
  return handleLocalAiRequest({ pathname, method, body, profile, read });
}

async function createProvider(
  overrides: Record<string, unknown> = {},
): Promise<AIProvider> {
  return (await call("/v1/ai/providers", "POST", {
    provider: "openai",
    model: "gpt-4.1-mini",
    api_key: "sk-secret-value",
    enabled: true,
    ...overrides,
  })) as AIProvider;
}

beforeEach(() => {
  vi.clearAllMocks();
  localStorage.clear();
  mocks.save.mockResolvedValue(undefined);
  mocks.remove.mockResolvedValue(undefined);
  mocks.probe.mockResolvedValue("gpt-4.1-mini responded");
});

describe("local AI provider store", () => {
  it("reports status, stores metadata locally and keeps secrets out of storage", async () => {
    await expect(call("/v1/ai/status", "GET")).resolves.toEqual({
      available: false,
      providers: 0,
      master_key: true,
      local: true,
    });
    await expect(call("/v1/ai/providers", "GET")).resolves.toEqual([]);

    const created = await createProvider();
    expect(created.id).toMatch(/^local-/);
    expect(created.provider).toBe("openai");
    expect(created.model).toBe("gpt-4.1-mini");
    expect(created.base_url).toBeNull();
    expect(created.enabled).toBe(true);
    expect(JSON.stringify(created)).not.toContain("sk-secret-value");
    expect(mocks.save).toHaveBeenCalledWith(created.id, "sk-secret-value");
    expect(localStorage.getItem("fin:local-ai-providers:profile-1")).not.toContain(
      "sk-secret-value",
    );
    for (const key of Object.keys(localStorage)) {
      expect(localStorage.getItem(key) ?? "").not.toContain("sk-secret-value");
    }

    await expect(call("/v1/ai/status", "GET")).resolves.toEqual({
      available: true,
      providers: 1,
      master_key: true,
      local: true,
    });
    await expect(call("/v1/ai/providers", "GET")).resolves.toEqual([created]);
    await expect(createProvider()).rejects.toThrow("this provider is already configured");
    await expect(
      createProvider({ provider: "anthropic", model: "claude-sonnet-4-5", api_key: "" }),
    ).rejects.toThrow("API key is required for this provider.");
    await expect(
      createProvider({ provider: "anthropic", model: "", api_key: "k" }),
    ).rejects.toThrow("Model is required.");
    await expect(
      createProvider({ provider: "anthropic", model: "m", api_key: "k", base_url: "ftp://x" }),
    ).rejects.toThrow("Base URL must start with http:// or https://.");
  });

  it("updates, tests and removes providers, including keyring failures", async () => {
    const created = await createProvider();
    await expect(call(`/v1/ai/providers/${created.id}`, "PATCH", { model: "gpt-4.1" }))
      .resolves.toMatchObject({ id: created.id, model: "gpt-4.1", enabled: true });
    await expect(
      call(`/v1/ai/providers/${created.id}`, "PATCH", {
        api_key: "sk-updated",
        base_url: "https://api.example.com/v1/",
      }),
    ).resolves.toMatchObject({ base_url: "https://api.example.com/v1" });
    expect(mocks.save).toHaveBeenLastCalledWith(created.id, "sk-updated");

    await expect(call(`/v1/ai/providers/${created.id}/test`, "POST")).resolves.toEqual({
      provider: "openai",
      ok: true,
      message: "gpt-4.1-mini responded",
    });
    expect(mocks.probe).toHaveBeenCalledWith(
      created.id,
      "openai",
      "gpt-4.1",
      "https://api.example.com/v1",
    );

    mocks.probe.mockRejectedValue("openai rejected the API key");
    await expect(call(`/v1/ai/providers/${created.id}/test`, "POST")).resolves.toEqual({
      provider: "openai",
      ok: false,
      message: "openai rejected the API key",
    });
    const afterFailure = (await call("/v1/ai/providers", "GET")) as AIProvider[];
    expect(afterFailure[0]?.last_error).toBe("openai rejected the API key");

    await expect(
      call(`/v1/ai/providers/${created.id}`, "PATCH", { enabled: false }),
    ).resolves.toMatchObject({ enabled: false });
    await expect(call("/v1/ai/status", "GET")).resolves.toMatchObject({
      available: false,
      providers: 0,
    });

    await expect(call(`/v1/ai/providers/${created.id}`, "DELETE")).resolves.toBeUndefined();
    expect(mocks.remove).toHaveBeenCalledWith(created.id);
    await expect(call("/v1/ai/providers", "GET")).resolves.toEqual([]);
    await expect(call(`/v1/ai/providers/${created.id}`, "DELETE")).rejects.toThrow(
      "AI provider not found",
    );
  });

  it("handles the mock provider without a key and a keyring failure without fallback", async () => {
    const mock = await createProvider({ provider: "mock", model: "mock", api_key: "" });
    expect(mocks.save).not.toHaveBeenCalled();
    await expect(call(`/v1/ai/providers/${mock.id}/test`, "POST")).resolves.toEqual({
      provider: "mock",
      ok: true,
      message: "mock provider always available",
    });
    await expect(call(`/v1/ai/providers/${mock.id}`, "DELETE")).resolves.toBeUndefined();
    expect(mocks.remove).not.toHaveBeenCalled();

    mocks.save.mockRejectedValue("The OS keyring is unavailable; AI provider keys cannot be saved or read.");
    await expect(createProvider({ provider: "deepseek", model: "deepseek-chat", api_key: "k" }))
      .rejects.toThrow("The OS keyring is unavailable");
    await expect(call("/v1/ai/providers", "GET")).resolves.toEqual([]);
  });
});

describe("local Ask", () => {
  it("runs the deterministic mock provider with citations and no native chat", async () => {
    await createProvider({ provider: "mock", model: "mock", api_key: "" });
    const response = (await call("/v1/ai/ask", "POST", {
      question: "How much did I spend?",
    })) as AIAskResponse;
    expect(mocks.chat).not.toHaveBeenCalled();
    expect(response).toMatchObject({
      answer: "(mock) How much did I spend?",
      insufficient_data: false,
      provider: "mock",
      model: "mock",
      tools_used: [],
      proposed_actions: [],
    });
    expect(response.citations).toEqual({
      transaction_ids: ["tx-1"],
      aggregate_ids: ["month.net"],
    });
    expect(response.cited_transactions).toEqual([transaction]);
    expect(response.context_summary).toContain("2 accounts");
    expect(response.context_summary).toContain(`month ${month}`);
    expect(response.context_summary).toContain("1 budget");
    expect(response.usage.total_tokens).toBeGreaterThan(0);
  });

  it("sends local context and history, validates citations and builds validated drafts", async () => {
    const created = await createProvider();
    mocks.chat.mockResolvedValue({
      provider: "openai",
      model: "gpt-4.1-mini",
      text: JSON.stringify({
        answer: "Preparé un borrador de gasto de 12,00 € en Bodega.",
        insufficient_data: false,
        citations: {
          transaction_ids: ["tx-1", "tx-missing"],
          aggregate_ids: ["month.net", "fake.aggregate"],
        },
        proposed_actions: [
          {
            kind: "create_transaction",
            direction: "expense",
            amount_minor: 1200,
            currency: "eur",
            account_id: "account-1",
            date: "2026-12-24",
            counterparty: "Bodega",
            description: "Compra semanal",
            category_id: "cat-1",
            name: null,
            recurrence: null,
            notes: "from receipt",
          },
          {
            kind: "create_transaction",
            direction: "expense",
            amount_minor: 2000,
            currency: "EUR",
            account_id: null,
            date: "2026-12-25",
            counterparty: "Cafe",
            description: null,
            category_id: "cat-2",
            name: null,
            recurrence: null,
            notes: null,
          },
          {
            kind: "create_transaction",
            direction: "income",
            amount_minor: 500,
            currency: "USD",
            account_id: "archived-1",
            date: "2026-12-25",
            counterparty: "Refund",
            description: null,
            category_id: null,
            name: null,
            recurrence: null,
            notes: null,
          },
          {
            kind: "create_planned_event",
            direction: "income",
            amount_minor: 1000,
            currency: "EUR",
            account_id: "account-1",
            date: "2027-01-01",
            counterparty: "Rent",
            description: null,
            category_id: null,
            name: "Rent",
            recurrence: "monthly",
            notes: null,
          },
        ],
      }),
      usage: { input_tokens: 120, output_tokens: 30, total_tokens: 150 },
      finish_reason: "stop",
    });

    const input: AIAskInput = {
      question: "Registrá el gasto de Bodega",
      history: [
        { role: "user", content: "Hola" },
        { role: "assistant", content: "Hola, ¿qué necesitás?" },
      ],
    };
    const response = (await call("/v1/ai/ask", "POST", input)) as AIAskResponse;

    const chatRequest = mocks.chat.mock.calls[0]?.[0] as {
      provider_id: string;
      provider: string;
      model: string;
      base_url: string | null;
      max_tokens: number;
      temperature: number;
      messages: Array<{ role: string; content: string; images?: unknown[] }>;
      response_schema: unknown;
    };
    expect(chatRequest.provider_id).toBe(created.id);
    expect(chatRequest.provider).toBe("openai");
    expect(chatRequest.model).toBe("gpt-4.1-mini");
    expect(chatRequest.base_url).toBeNull();
    expect(chatRequest.max_tokens).toBe(3000);
    expect(chatRequest.temperature).toBe(0.2);
    expect(chatRequest.messages[0]?.role).toBe("system");
    expect(chatRequest.messages[1]?.content).toBe("Hola");
    expect(chatRequest.messages[2]?.role).toBe("assistant");
    const contextMessage = JSON.parse(chatRequest.messages[3]?.content ?? "{}") as {
      question: string;
      data: Record<string, unknown>;
    };
    expect(contextMessage.question).toBe("Registrá el gasto de Bodega");
    expect(contextMessage.data.currency).toBe("EUR");
    expect(contextMessage.data.month).toMatchObject({
      income_minor: 50_000,
      expenses_minor: 1_200,
      net_minor: 48_800,
    });
    expect(
      (contextMessage.data.transactions as Array<Record<string, unknown>>)[0],
    ).toMatchObject({ transaction_id: "tx-1", amount_formatted: formatMinor(-1200, "EUR") });
    expect((contextMessage.data.accounts as Array<Record<string, unknown>>)[0]).toMatchObject({
      account_id: "account-1",
      balance_minor: 12_500,
      archived: false,
    });
    expect(contextMessage.data.aggregates).toMatchObject({
      "month.net": { amount_minor: 48_800, currency: "EUR" },
    });
    expect(chatRequest.response_schema).toMatchObject({ type: "object" });

    expect(response.provider).toBe("openai");
    expect(response.model).toBe("gpt-4.1-mini");
    expect(response.answer).toBe("Preparé un borrador de gasto de 12,00 € en Bodega.");
    expect(response.insufficient_data).toBe(false);
    expect(response.citations).toEqual({
      transaction_ids: ["tx-1"],
      aggregate_ids: ["month.net"],
    });
    expect(response.cited_transactions).toEqual([transaction]);
    expect(response.usage).toEqual({
      input_tokens: 120,
      output_tokens: 30,
      total_tokens: 150,
    });
    expect(response.context_summary).toContain("2 drafts proposed");
    expect(response.proposed_actions).toHaveLength(2);
    expect(response.proposed_actions?.[0]).toMatchObject({
      kind: "create_transaction",
      direction: "expense",
      amount_minor: -1200,
      amount_formatted: formatMinor(-1200, "EUR"),
      currency: "EUR",
      account_id: "account-1",
      account_name: "Checking",
      date: "2026-12-24",
      counterparty: "Bodega",
      category_id: "cat-1",
      category_name: "Food",
      duplicate_transactions: [transaction],
    });
    expect(response.proposed_actions?.[1]).toMatchObject({
      amount_minor: -2000,
      account_id: "account-1",
      category_id: null,
      category_name: null,
      counterparty: "Cafe",
      duplicate_transactions: [],
    });
    const providers = (await call("/v1/ai/providers", "GET")) as AIProvider[];
    expect(providers[0]?.last_used_at).not.toBeNull();
    expect(providers[0]?.last_error).toBeNull();
  });

  it("marks insufficient data and parses fenced JSON answers", async () => {
    await createProvider();
    mocks.chat.mockResolvedValue({
      provider: "openai",
      model: "gpt-4.1-mini",
      text: "```json\n{\"answer\":\"No data\",\"insufficient_data\":false,\"citations\":{\"transaction_ids\":[],\"aggregate_ids\":[]},\"proposed_actions\":[]}\n```",
      usage: { input_tokens: 1, output_tokens: 1, total_tokens: 2 },
      finish_reason: "stop",
    });
    const response = (await call("/v1/ai/ask", "POST", { question: "Why?" })) as AIAskResponse;
    expect(response.insufficient_data).toBe(true);
    expect(response.answer).toBe("I don't have enough data in your records to answer that.");
  });

  it("reports safe provider errors and records last_error", async () => {
    await createProvider();
    mocks.chat.mockRejectedValue("openai rejected the API key");
    await expect(call("/v1/ai/ask", "POST", { question: "Hi" })).rejects.toThrow(
      "openai rejected the API key",
    );
    const providers = (await call("/v1/ai/providers", "GET")) as AIProvider[];
    expect(providers[0]?.last_error).toBe("openai rejected the API key");

    mocks.chat.mockResolvedValue({
      provider: "openai",
      model: "gpt-4.1-mini",
      text: "not json",
      usage: { input_tokens: 0, output_tokens: 0, total_tokens: 0 },
      finish_reason: "stop",
    });
    await expect(call("/v1/ai/ask", "POST", { question: "Hi" })).rejects.toThrow(
      "The AI provider returned an invalid answer.",
    );

    mocks.chat.mockResolvedValue({
      provider: "openai",
      model: "gpt-4.1-mini",
      text: "",
      usage: { input_tokens: 0, output_tokens: 0, total_tokens: 0 },
      finish_reason: "length",
    });
    await expect(call("/v1/ai/ask", "POST", { question: "Hi" })).rejects.toThrow(
      "The AI provider ran out of output tokens before answering.",
    );
  });

  it("requires an enabled provider and rejects server-only AI endpoints locally", async () => {
    await expect(call("/v1/ai/ask", "POST", { question: "Hi" })).rejects.toThrow(
      "no AI provider is configured",
    );
    const created = await createProvider();
    await expect(
      call("/v1/ai/ask", "POST", { question: "Hi", provider_id: "missing" }),
    ).rejects.toThrow("AI provider not found");
    await call(`/v1/ai/providers/${created.id}`, "PATCH", { enabled: false });
    await expect(
      call("/v1/ai/ask", "POST", { question: "Hi", provider_id: created.id }),
    ).rejects.toThrow("the selected AI provider is disabled");
    await expect(call("/v1/ai/ask", "POST", { question: "Hi" })).rejects.toThrow(
      "no AI provider is configured",
    );
    await expect(call("/v1/ai/ocr", "POST", {})).rejects.toThrow(
      "This AI feature is not available in a device-only profile yet.",
    );
  });

  it("accepts images, rejects PDF attachments locally and keeps history order", async () => {
    await createProvider();
    mocks.chat.mockResolvedValue({
      provider: "openai",
      model: "gpt-4.1-mini",
      text: JSON.stringify({
        answer: "This is Bodega.",
        insufficient_data: false,
        citations: { transaction_ids: ["tx-1"], aggregate_ids: [] },
        proposed_actions: [],
      }),
      usage: { input_tokens: 1, output_tokens: 1, total_tokens: 2 },
      finish_reason: "stop",
    });
    await call("/v1/ai/ask", "POST", {
      question: "",
      attachments: [
        {
          filename: "receipt.png",
          media_type: "image/png",
          data_base64: "AAAA",
        },
      ],
    });
    const sent = mocks.chat.mock.calls[0]?.[0] as {
      messages: Array<{ role: string; content: string; images?: Array<{ media_type: string; data_base64: string }> }>;
    };
    const userMessage = sent.messages[sent.messages.length - 1];
    expect(userMessage?.images).toEqual([{ media_type: "image/png", data_base64: "AAAA" }]);
    expect(JSON.parse(userMessage?.content ?? "{}").question).toBe(
      "Register or analyze this attachment.",
    );

    mocks.chat.mockClear();
    await expect(
      call("/v1/ai/ask", "POST", {
        question: "Read this",
        attachments: [
          {
            filename: "statement.pdf",
            media_type: "application/pdf",
            data_base64: "AAAA",
          },
        ],
      }),
    ).rejects.toThrow(
      "PDF attachments are not supported in local mode yet. Attach an image instead.",
    );
    expect(mocks.chat).not.toHaveBeenCalled();
  });

  it("builds drafts for recurring items, goals and budgets", async () => {
    await createProvider();
    mocks.chat.mockResolvedValue({
      provider: "openai",
      model: "gpt-4.1-mini",
      text: JSON.stringify({
        answer: "Preparé los borradores.",
        insufficient_data: false,
        citations: { transaction_ids: [], aggregate_ids: [] },
        proposed_actions: [
          {
            kind: "create_subscription",
            direction: "income",
            amount_minor: 50000,
            currency: "EUR",
            account_id: null,
            date: "2027-01-01",
            counterparty: null,
            description: null,
            category_id: null,
            name: "Sueldo",
            recurrence: "monthly",
            period: null,
            notes: null,
          },
          {
            kind: "create_goal",
            direction: "expense",
            amount_minor: 120000,
            currency: "EUR",
            account_id: "account-1",
            date: "2027-06-01",
            counterparty: null,
            description: null,
            category_id: null,
            name: "Viaje",
            recurrence: null,
            period: null,
            notes: null,
          },
          {
            kind: "create_budget",
            direction: "expense",
            amount_minor: 60000,
            currency: "EUR",
            account_id: null,
            date: null,
            counterparty: null,
            description: null,
            category_id: "cat-1",
            name: null,
            recurrence: null,
            period: "month",
            notes: null,
          },
          {
            kind: "create_subscription",
            direction: "expense",
            amount_minor: 900,
            currency: "EUR",
            account_id: null,
            date: null,
            counterparty: null,
            description: null,
            category_id: null,
            name: "Netflix",
            recurrence: "monthly",
            period: null,
            notes: null,
          },
        ],
      }),
      usage: { input_tokens: 80, output_tokens: 20, total_tokens: 100 },
      finish_reason: "stop",
    });

    const response = (await call("/v1/ai/ask", "POST", {
      question: "Anotá mi sueldo, una meta y un presupuesto",
    })) as AIAskResponse;

    expect(response.proposed_actions).toHaveLength(3);
    expect(response.proposed_actions?.[0]).toMatchObject({
      kind: "create_subscription",
      direction: "income",
      amount_minor: 50000,
      currency: "EUR",
      name: "Sueldo",
      recurrence: "monthly",
      date: "2027-01-01",
    });
    expect(response.proposed_actions?.[1]).toMatchObject({
      kind: "create_goal",
      amount_minor: 120000,
      name: "Viaje",
      account_id: "account-1",
      account_name: "Checking",
      date: "2027-06-01",
    });
    expect(response.proposed_actions?.[2]).toMatchObject({
      kind: "create_budget",
      amount_minor: 60000,
      category_id: "cat-1",
      category_name: "Food",
      period: "month",
    });
  });
});
