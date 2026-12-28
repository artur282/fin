/**
 * Local-profile AI providers and Ask orchestration.
 *
 * Provider metadata lives in localStorage; API keys go to the OS keyring
 * through the desktop bridge and never come back to the page. The offline
 * request layer routes `/v1/ai/status`, `/v1/ai/providers*` and `/v1/ai/ask`
 * here when the profile is `local`, so the UI keeps calling the same API
 * client in both modes and never asks for a server.
 */

import { AI_PROVIDERS, providerRequiresApiKey } from "./ai";
import { formatRateMicros } from "./fx";
import { todayIsoDate } from "./format";
import { formatMinor, isValidCurrencyCode, normalizeCurrency } from "./money";
import {
  nativeAiChat,
  nativeAiDeleteSecret,
  nativeAiProbe,
  nativeAiSaveSecret,
  nativeErrorMessage,
  type NativeAiMessage,
  type NativeProfile,
} from "./native";
import { currentMonthIso } from "./reports";
import type {
  Account,
  AccountBalance,
  AIAskHistoryMessage,
  AIAskInput,
  AIAskResponse,
  AIAttachmentMediaType,
  AICitations,
  AIProposedAction,
  AIProvider,
  AIProviderCreateInput,
  AIProviderName,
  AIProviderPatch,
  AIProviderTest,
  AIStatus,
  AIUsage,
  BudgetStatus,
  Category,
  FxRate,
  Goal,
  MonthlyReport,
  Subscription,
  Transaction,
  TransactionPage,
} from "./types";

const PROVIDERS_STORAGE_PREFIX = "fin:local-ai-providers:";
const MAX_ATTACHMENTS = 4;
const MAX_ATTACHMENT_BASE64 = 7_000_000;
const IMAGE_TYPES: ReadonlySet<string> = new Set(["image/jpeg", "image/png", "image/webp"]);

/** Reads the keyring-safe local AI metadata; secrets never live here. */
interface LocalAiProviderRecord {
  id: string;
  provider: AIProviderName;
  model: string;
  base_url: string | null;
  enabled: boolean;
  last_used_at: string | null;
  last_error: string | null;
  created_at: string;
  updated_at: string;
}

/** The read seam the offline layer passes in, avoiding an import cycle. */
export type LocalAiRead = (
  path: string,
  init?: { method?: string; body?: unknown },
) => Promise<unknown>;

export interface LocalAiRequestContext {
  pathname: string;
  method: string;
  body: unknown;
  profile: NativeProfile;
  read: LocalAiRead;
}

interface AggregateValue {
  label: string;
  amount_minor: number;
  currency: string;
  amount_formatted: string;
}

interface LocalAskContext {
  context: Record<string, unknown>;
  aggregates: Record<string, AggregateValue>;
  recent: Transaction[];
  accounts: Account[];
  categories: Category[];
  allTransactions: Transaction[];
  budgets: BudgetStatus[];
  subscriptions: Subscription[];
  month: string;
}

function storageKey(profileId: string): string {
  return `${PROVIDERS_STORAGE_PREFIX}${profileId}`;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function readProviders(profileId: string): LocalAiProviderRecord[] {
  try {
    if (typeof localStorage === "undefined") {
      return [];
    }
    const raw = localStorage.getItem(storageKey(profileId));
    if (!raw) {
      return [];
    }
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed)) {
      return [];
    }
    return parsed.filter(
      (item): item is LocalAiProviderRecord =>
        isRecord(item) &&
        typeof item.id === "string" &&
        typeof item.provider === "string" &&
        typeof item.model === "string" &&
        typeof item.enabled === "boolean" &&
        typeof item.created_at === "string" &&
        typeof item.updated_at === "string",
    );
  } catch {
    return [];
  }
}

function writeProviders(profileId: string, providers: LocalAiProviderRecord[]): void {
  try {
    if (typeof localStorage === "undefined") {
      throw new Error("storage unavailable");
    }
    localStorage.setItem(storageKey(profileId), JSON.stringify(providers));
  } catch {
    throw new Error("Could not save AI providers on this device.");
  }
}

function publicProvider(record: LocalAiProviderRecord): AIProvider {
  return {
    id: record.id,
    provider: record.provider,
    model: record.model,
    base_url: record.base_url ?? null,
    enabled: record.enabled,
    last_used_at: record.last_used_at ?? null,
    last_error: record.last_error ?? null,
    created_at: record.created_at,
    updated_at: record.updated_at,
  };
}

function newProviderId(): string {
  const cryptoObject = globalThis.crypto as { randomUUID?: () => string } | undefined;
  if (cryptoObject?.randomUUID) {
    return `local-${cryptoObject.randomUUID()}`;
  }
  return `local-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}

function knownProvider(value: unknown): AIProviderName {
  if (typeof value === "string") {
    const match = AI_PROVIDERS.find((option) => option.value === value);
    if (match) {
      return match.value;
    }
  }
  throw new Error("Choose a supported AI provider.");
}

function validateBaseUrl(value: unknown): string | null {
  if (value === undefined || value === null) {
    return null;
  }
  if (typeof value !== "string") {
    throw new Error("Base URL must start with http:// or https://.");
  }
  const trimmed = value.trim();
  if (trimmed === "") {
    return null;
  }
  if (!/^https?:\/\//.test(trimmed)) {
    throw new Error("Base URL must start with http:// or https://.");
  }
  return trimmed.replace(/\/+$/, "");
}

function optionalText(value: unknown, maxLength: number): string | null {
  if (typeof value !== "string") {
    return null;
  }
  const trimmed = value.trim();
  return trimmed === "" ? null : trimmed.slice(0, maxLength);
}

function arrayOf<T>(value: unknown): T[] {
  return Array.isArray(value) ? (value as T[]) : [];
}

function localStatus(profileId: string): AIStatus {
  const providers = readProviders(profileId);
  const enabled = providers.filter((provider) => provider.enabled).length;
  return {
    available: enabled > 0,
    providers: enabled,
    master_key: true,
    local: true,
  };
}

async function createProvider(
  profileId: string,
  raw: unknown,
): Promise<AIProvider> {
  if (!isRecord(raw)) {
    throw new Error("The provider payload must be a JSON object.");
  }
  const input = raw as Partial<AIProviderCreateInput>;
  const provider = knownProvider(input.provider);
  const model = typeof input.model === "string" ? input.model.trim() : "";
  if (model === "") {
    throw new Error("Model is required.");
  }
  const baseUrl = validateBaseUrl(input.base_url);
  const needsKey = providerRequiresApiKey(provider);
  const apiKey = typeof input.api_key === "string" ? input.api_key.trim() : "";
  if (needsKey && apiKey === "") {
    throw new Error("API key is required for this provider.");
  }
  const providers = readProviders(profileId);
  if (providers.some((item) => item.provider === provider)) {
    throw new Error("this provider is already configured");
  }
  const now = new Date().toISOString();
  const id = newProviderId();
  if (needsKey) {
    await nativeAiSaveSecret(id, apiKey);
  }
  const record: LocalAiProviderRecord = {
    id,
    provider,
    model,
    base_url: baseUrl,
    enabled: input.enabled !== false,
    last_used_at: null,
    last_error: null,
    created_at: now,
    updated_at: now,
  };
  writeProviders(profileId, [...providers, record]);
  return publicProvider(record);
}

async function updateProvider(
  profileId: string,
  providerId: string,
  raw: unknown,
): Promise<AIProvider> {
  if (!isRecord(raw)) {
    throw new Error("The provider payload must be a JSON object.");
  }
  const patch = raw as AIProviderPatch;
  const providers = readProviders(profileId);
  const index = providers.findIndex((item) => item.id === providerId);
  if (index < 0) {
    throw new Error("AI provider not found");
  }
  const current = providers[index] as LocalAiProviderRecord;
  const needsKey = providerRequiresApiKey(current.provider);
  if (patch.api_key !== undefined && patch.api_key !== null) {
    if (!needsKey) {
      throw new Error("the mock provider does not use an API key");
    }
    const apiKey = typeof patch.api_key === "string" ? patch.api_key.trim() : "";
    if (apiKey === "") {
      throw new Error("API key is required for this provider.");
    }
    await nativeAiSaveSecret(current.id, apiKey);
  }
  const next: LocalAiProviderRecord = {
    ...current,
    model:
      patch.model !== undefined && typeof patch.model === "string"
        ? patch.model.trim()
        : current.model,
    base_url: patch.base_url !== undefined ? validateBaseUrl(patch.base_url) : current.base_url,
    enabled: patch.enabled !== undefined ? patch.enabled === true : current.enabled,
    updated_at: new Date().toISOString(),
  };
  if (next.model === "") {
    throw new Error("Model is required.");
  }
  const updated = [...providers];
  updated[index] = next;
  writeProviders(profileId, updated);
  return publicProvider(next);
}

async function deleteProvider(profileId: string, providerId: string): Promise<void> {
  const providers = readProviders(profileId);
  const existing = providers.find((item) => item.id === providerId);
  if (!existing) {
    throw new Error("AI provider not found");
  }
  if (providerRequiresApiKey(existing.provider)) {
    await nativeAiDeleteSecret(providerId).catch(() => undefined);
  }
  writeProviders(
    profileId,
    providers.filter((item) => item.id !== providerId),
  );
}

function patchProviderRecord(
  profileId: string,
  providerId: string,
  patch: Partial<LocalAiProviderRecord>,
): void {
  const providers = readProviders(profileId);
  const index = providers.findIndex((item) => item.id === providerId);
  if (index < 0) {
    return;
  }
  const current = providers[index] as LocalAiProviderRecord;
  const updated = [...providers];
  updated[index] = { ...current, ...patch, updated_at: new Date().toISOString() };
  try {
    writeProviders(profileId, updated);
  } catch {
    // A bookkeeping update must not hide the provider answer or error.
  }
}

async function testProvider(
  profileId: string,
  providerId: string,
): Promise<AIProviderTest> {
  const providers = readProviders(profileId);
  const provider = providers.find((item) => item.id === providerId);
  if (!provider) {
    throw new Error("AI provider not found");
  }
  if (provider.provider === "mock") {
    patchProviderRecord(profileId, provider.id, { last_error: null });
    return {
      provider: provider.provider,
      ok: true,
      message: "mock provider always available",
    };
  }
  try {
    const message = await nativeAiProbe(
      provider.id,
      provider.provider,
      provider.model,
      provider.base_url ?? null,
    );
    patchProviderRecord(profileId, provider.id, { last_error: null });
    return { provider: provider.provider, ok: true, message };
  } catch (caught) {
    const message = nativeErrorMessage(caught);
    patchProviderRecord(profileId, provider.id, { last_error: message.slice(0, 255) });
    return { provider: provider.provider, ok: false, message };
  }
}

function selectedProvider(
  providers: LocalAiProviderRecord[],
  providerId: string | undefined,
): LocalAiProviderRecord {
  let provider: LocalAiProviderRecord | undefined;
  if (providerId) {
    provider = providers.find((item) => item.id === providerId);
    if (!provider) {
      throw new Error("AI provider not found");
    }
  } else {
    provider = providers.find((item) => item.enabled);
  }
  if (!provider) {
    throw new Error("no AI provider is configured");
  }
  if (!provider.enabled) {
    throw new Error("the selected AI provider is disabled");
  }
  return provider;
}

async function buildAskContext(
  profile: NativeProfile,
  read: LocalAiRead,
): Promise<LocalAskContext> {
  const month = currentMonthIso();
  const currency = normalizeCurrency(profile.baseCurrency);
  const [
    accountsRaw,
    balancesRaw,
    categoriesRaw,
    transactionsRaw,
    reportRaw,
    budgetsRaw,
    subscriptionsRaw,
    goalsRaw,
    fxRatesRaw,
  ] = await Promise.all([
    read("/v1/accounts?include_archived=true"),
    read("/v1/accounts/balances?include_archived=true"),
    read("/v1/categories"),
    read("/v1/transactions?limit=200"),
    read(`/v1/reports/monthly?month=${encodeURIComponent(month)}&currency=${encodeURIComponent(currency)}`),
    read(`/v1/budgets/status?month=${encodeURIComponent(month)}`),
    read("/v1/subscriptions"),
    read("/v1/goals"),
    read("/v1/fx-rates"),
  ]);
  const accounts = arrayOf<Account>(accountsRaw);
  const balances = arrayOf<AccountBalance>(balancesRaw);
  const categories = arrayOf<Category>(categoriesRaw);
  const allTransactions =
    isRecord(transactionsRaw) && Array.isArray(transactionsRaw.items)
      ? (transactionsRaw.items as Transaction[])
      : arrayOf<Transaction>((transactionsRaw as TransactionPage | null)?.items);
  const report = isRecord(reportRaw)
    ? (reportRaw as unknown as MonthlyReport)
    : ({
        month,
        currency,
        income_minor: 0,
        expenses_minor: 0,
        net_minor: 0,
        top_categories: [],
        top_counterparties: [],
        subscriptions: { count: 0, monthly_minor: 0 },
        budget_variance: [],
        excluded_transactions: 0,
        note: "",
        converted_transactions: 0,
        applied_rates: [],
      } as MonthlyReport);
  const budgets = arrayOf<BudgetStatus>(budgetsRaw);
  const subscriptions = arrayOf<Subscription>(subscriptionsRaw).filter((item) =>
    ["detected", "confirmed"].includes(item.status),
  );
  const goals = arrayOf<Goal>(goalsRaw);
  const fxRates = arrayOf<FxRate>(fxRatesRaw);
  const recent = allTransactions.slice(0, 20);
  const balanceByAccount = new Map(balances.map((item) => [item.account_id, item.balance_minor]));

  const aggregates: Record<string, AggregateValue> = {};
  const accountRows = accounts.map((account) => {
    const balance = balanceByAccount.get(account.id) ?? 0;
    const entry: AggregateValue = {
      label: `${account.name} balance`,
      amount_minor: balance,
      currency: account.currency,
      amount_formatted: formatMinor(balance, account.currency),
    };
    aggregates[`account.${account.id}.balance`] = entry;
    return {
      account_id: account.id,
      name: account.name,
      currency: account.currency,
      archived: account.archived_at !== null,
      balance_minor: balance,
      balance_formatted: entry.amount_formatted,
    };
  });

  const monthTotals = {
    month: report.month,
    currency: report.currency,
    income_minor: report.income_minor,
    expenses_minor: report.expenses_minor,
    net_minor: report.net_minor,
    income_formatted: formatMinor(report.income_minor, report.currency),
    expenses_formatted: formatMinor(report.expenses_minor, report.currency),
    net_formatted: formatMinor(report.net_minor, report.currency),
  };
  aggregates["month.income"] = {
    label: "Income this month",
    amount_minor: report.income_minor,
    currency: report.currency,
    amount_formatted: monthTotals.income_formatted,
  };
  aggregates["month.expenses"] = {
    label: "Expenses this month",
    amount_minor: report.expenses_minor,
    currency: report.currency,
    amount_formatted: monthTotals.expenses_formatted,
  };
  aggregates["month.net"] = {
    label: "Net cashflow this month",
    amount_minor: report.net_minor,
    currency: report.currency,
    amount_formatted: monthTotals.net_formatted,
  };

  const budgetRows = budgets.map((budget) => {
    const amountFormatted = formatMinor(budget.amount_minor, budget.currency);
    const spentFormatted = formatMinor(budget.spent_minor, budget.currency);
    const remainingFormatted = formatMinor(budget.remaining_minor, budget.currency);
    aggregates[`budget.${budget.budget_id}.spent`] = {
      label: `Spent in budget ${budget.category_name ?? "all expenses"}`,
      amount_minor: budget.spent_minor,
      currency: budget.currency,
      amount_formatted: spentFormatted,
    };
    aggregates[`budget.${budget.budget_id}.amount`] = {
      label: `Limit of budget ${budget.category_name ?? "all expenses"}`,
      amount_minor: budget.amount_minor,
      currency: budget.currency,
      amount_formatted: amountFormatted,
    };
    return {
      budget_id: budget.budget_id,
      category_id: budget.category_id,
      category_name: budget.category_name,
      period: budget.period,
      currency: budget.currency,
      amount_minor: budget.amount_minor,
      amount_formatted: amountFormatted,
      spent_minor: budget.spent_minor,
      spent_formatted: spentFormatted,
      remaining_minor: budget.remaining_minor,
      remaining_formatted: remainingFormatted,
      percent: budget.percent,
      alert: budget.alert,
    };
  });

  const context = {
    as_of: todayIsoDate(),
    currency,
    accounts: accountRows,
    categories: categories.map((category) => ({
      category_id: category.id,
      name: category.name,
      kind: category.kind,
      bucket: category.bucket ?? null,
    })),
    month: monthTotals,
    budgets: budgetRows,
    subscriptions: subscriptions.map((item) => ({
      subscription_id: item.id,
      merchant: item.merchant,
      amount_minor: item.amount_minor,
      amount_formatted: formatMinor(item.amount_minor, item.currency),
      currency: item.currency,
      cadence: item.cadence,
      next_renewal: item.next_renewal,
      status: item.status,
      direction: item.direction === "income" ? "income" : "expense",
    })),
    goals: goals.map((goal) => {
      const progress = goal.account_id ? balanceByAccount.get(goal.account_id) ?? 0 : 0;
      return {
        goal_id: goal.id,
        name: goal.name,
        target_minor: goal.target_minor,
        target_formatted: formatMinor(goal.target_minor, goal.currency),
        currency: goal.currency,
        target_date: goal.target_date,
        progress_minor: progress,
        progress_formatted: formatMinor(progress, goal.currency),
      };
    }),
    fx_rates: fxRates.map((rate) => ({
      from_currency: rate.from_currency,
      to_currency: rate.to_currency,
      rate_date: rate.rate_date,
      rate_micros: rate.rate_micros,
      rate: formatRateMicros(rate.rate_micros),
      source: rate.source ?? "manual",
    })),
    transactions: recent.map((transaction) => ({
      transaction_id: transaction.id,
      date: transaction.date,
      amount_minor: transaction.amount_minor,
      amount_formatted: formatMinor(transaction.amount_minor, transaction.currency),
      currency: transaction.currency,
      counterparty: transaction.counterparty,
      description: transaction.description,
      category_id: transaction.category_id,
      account_id: transaction.account_id,
    })),
    aggregates,
  };
  return {
    context,
    aggregates,
    recent,
    accounts,
    categories,
    allTransactions,
    budgets,
    subscriptions,
    month,
  };
}

const LOCAL_ASK_SYSTEM = `You are the Fin financial assistant. Use ONLY the JSON data provided. Never invent transactions, amounts, categories or dates. Answer in the same language as the user's question. Cite every factual claim about existing data with transaction_ids from the provided transactions and/or aggregate_ids from the provided aggregates.

You can help the user record money by returning proposed_actions drafts. You never execute writes yourself; the user confirms each draft in the app. In this local profile these kinds are supported: create_transaction, create_subscription, create_goal and create_budget. Use only account_id and category_id values present in the provided data (accounts and categories); never invent ids. direction is "income" for money received (salary, received transfers, recurring income) and "expense" for money spent (purchases, subscriptions, budgets). amount_minor is always the positive magnitude; direction carries the sign.
- create_transaction: an expense or income movement. Requires an account_id whose currency matches the action currency and a date (YYYY-MM-DD); use as_of for "today" or "hoy".
- create_subscription: a recurring expense or recurring income (for example Netflix, gym, rent, salary). Use name (merchant or source), direction, amount_minor, currency, recurrence as the cadence (weekly, monthly, quarterly or yearly) and date as the next renewal date.
- create_goal: a savings goal. Use name, amount_minor as the positive target amount, currency, date as the target date, and optionally account_id when a matching account exists.
- create_budget: a spending limit. Use period (week, month, quarter or year), amount_minor as the positive limit, currency, and optionally category_id for an expense category (omit it for all expenses).
Use amount_formatted (major units) in prose; never convert amount_minor yourself. If a required value is missing or the request is ambiguous, ask the user instead of proposing an invalid action. Whenever your answer says you prepared, created, scheduled or proposed a draft ("borrador", "draft", "ready"), that draft MUST be present in proposed_actions; never claim a draft exists without returning it in the array. If the data does not answer a question and no action is proposed, set insufficient_data to true and explain what is missing. Do not give tax, legal or investment advice. Return JSON only with keys answer, insufficient_data, citations (transaction_ids, aggregate_ids) and proposed_actions. Each proposed action has kind, direction, amount_minor, currency, account_id, date, counterparty, description, category_id, name, recurrence, period and notes.`;

const LOCAL_ASK_SCHEMA = {
  type: "object",
  additionalProperties: false,
  required: ["answer", "insufficient_data", "citations", "proposed_actions"],
  properties: {
    answer: { type: "string", maxLength: 4000 },
    insufficient_data: { type: "boolean" },
    citations: {
      type: "object",
      additionalProperties: false,
      required: ["transaction_ids", "aggregate_ids"],
      properties: {
        transaction_ids: { type: "array", items: { type: "string" } },
        aggregate_ids: { type: "array", items: { type: "string" } },
      },
    },
    proposed_actions: {
      type: "array",
      maxItems: 3,
      items: {
        type: "object",
        additionalProperties: false,
        required: [
          "kind",
          "direction",
          "amount_minor",
          "currency",
          "account_id",
          "date",
          "counterparty",
          "description",
          "category_id",
          "name",
          "recurrence",
          "notes",
        ],
        properties: {
          kind: {
            type: "string",
            enum: ["create_transaction", "create_subscription", "create_goal", "create_budget"],
          },
          direction: { type: "string", enum: ["income", "expense"] },
          amount_minor: { type: "integer" },
          currency: { type: "string" },
          account_id: { type: ["string", "null"] },
          date: { type: ["string", "null"] },
          counterparty: { type: ["string", "null"] },
          description: { type: ["string", "null"] },
          category_id: { type: ["string", "null"] },
          name: { type: ["string", "null"] },
          recurrence: { type: ["string", "null"] },
          period: { type: ["string", "null"] },
          notes: { type: ["string", "null"] },
        },
      },
    },
  },
};

interface RawAskStep {
  answer: string;
  insufficient_data: boolean;
  citations: { transaction_ids: string[]; aggregate_ids: string[] };
  proposed_actions: Record<string, unknown>[];
}

function parseAskStep(text: string, finishReason: string | null): RawAskStep {
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    const start = text.indexOf("{");
    const end = text.lastIndexOf("}");
    if (start >= 0 && end > start) {
      try {
        parsed = JSON.parse(text.slice(start, end + 1));
      } catch {
        parsed = undefined;
      }
    }
  }
  if (!isRecord(parsed)) {
    if (finishReason === "length") {
      throw new Error("The AI provider ran out of output tokens before answering.");
    }
    throw new Error("The AI provider returned an invalid answer.");
  }
  const answer = typeof parsed.answer === "string" ? parsed.answer : "";
  const citationsRaw = isRecord(parsed.citations) ? parsed.citations : {};
  const proposed = Array.isArray(parsed.proposed_actions)
    ? parsed.proposed_actions.filter(isRecord)
    : [];
  if (answer.trim() === "" && proposed.length === 0) {
    if (finishReason === "length") {
      throw new Error("The AI provider ran out of output tokens before answering.");
    }
    throw new Error("The AI provider returned an invalid answer.");
  }
  return {
    answer,
    insufficient_data: parsed.insufficient_data === true,
    citations: {
      transaction_ids: arrayOf<unknown>(citationsRaw.transaction_ids).filter(
        (item): item is string => typeof item === "string",
      ),
      aggregate_ids: arrayOf<unknown>(citationsRaw.aggregate_ids).filter(
        (item): item is string => typeof item === "string",
      ),
    },
    proposed_actions: proposed,
  };
}

function validDate(value: unknown): string | null {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) {
    return null;
  }
  const parsed = new Date(`${value}T00:00:00.000Z`);
  if (Number.isNaN(parsed.getTime()) || parsed.toISOString().slice(0, 10) !== value) {
    return null;
  }
  return value;
}

function finalizeProposedActions(
  rawActions: Record<string, unknown>[],
  accounts: Account[],
  categories: Category[],
  transactions: Transaction[],
): AIProposedAction[] {
  const activeAccounts = accounts.filter((account) => account.archived_at === null);
  const categoryById = new Map(categories.map((category) => [category.id, category]));
  const cadences = new Set(["weekly", "monthly", "quarterly", "yearly"]);
  const budgetPeriods = new Set(["week", "month", "quarter", "year"]);
  const finalized: AIProposedAction[] = [];
  for (const raw of rawActions) {
    if (finalized.length >= 3) {
      break;
    }
    const kind = raw.kind;
    if (
      kind !== "create_transaction" &&
      kind !== "create_subscription" &&
      kind !== "create_goal" &&
      kind !== "create_budget"
    ) {
      continue;
    }
    if (raw.direction !== "income" && raw.direction !== "expense") {
      continue;
    }
    const amount = raw.amount_minor;
    if (typeof amount !== "number" || !Number.isSafeInteger(amount) || amount <= 0) {
      continue;
    }
    if (typeof raw.currency !== "string") {
      continue;
    }
    const currency = normalizeCurrency(raw.currency);
    if (!isValidCurrencyCode(currency)) {
      continue;
    }
    const direction = raw.direction;
    if (kind === "create_subscription") {
      const name = (
        optionalText(raw.name, 120) ??
        optionalText(raw.counterparty, 160) ??
        ""
      ).trim();
      const date = validDate(raw.date);
      if (name === "" || date === null) {
        continue;
      }
      const cadence =
        typeof raw.recurrence === "string" && cadences.has(raw.recurrence)
          ? raw.recurrence
          : "monthly";
      const signedMinor = direction === "income" ? amount : -amount;
      finalized.push({
        kind: "create_subscription",
        direction,
        amount_minor: signedMinor,
        amount_formatted: formatMinor(signedMinor, currency),
        currency,
        account_id: null,
        account_name: null,
        date,
        counterparty: optionalText(raw.counterparty, 160),
        description: optionalText(raw.description, 2000),
        category_id: null,
        category_name: null,
        name,
        recurrence: cadence,
        period: null,
        notes: optionalText(raw.notes, 2000),
        duplicate_transactions: [],
      });
      continue;
    }
    if (kind === "create_goal") {
      const name = (
        optionalText(raw.name, 120) ??
        optionalText(raw.counterparty, 120) ??
        ""
      ).trim();
      const date = validDate(raw.date);
      if (name === "" || date === null) {
        continue;
      }
      const account =
        typeof raw.account_id === "string"
          ? activeAccounts.find(
              (item) =>
                item.id === raw.account_id && normalizeCurrency(item.currency) === currency,
            )
          : undefined;
      finalized.push({
        kind: "create_goal",
        direction,
        amount_minor: amount,
        amount_formatted: formatMinor(amount, currency),
        currency,
        account_id: account?.id ?? null,
        account_name: account?.name ?? null,
        date,
        counterparty: null,
        description: optionalText(raw.description, 2000),
        category_id: null,
        category_name: null,
        name,
        recurrence: null,
        period: null,
        notes: optionalText(raw.notes, 2000),
        duplicate_transactions: [],
      });
      continue;
    }
    if (kind === "create_budget") {
      const period =
        typeof raw.period === "string" && budgetPeriods.has(raw.period) ? raw.period : "month";
      const category =
        typeof raw.category_id === "string" ? categoryById.get(raw.category_id) ?? null : null;
      const expenseCategory = category && category.kind === "expense" ? category : null;
      finalized.push({
        kind: "create_budget",
        direction: "expense",
        amount_minor: amount,
        amount_formatted: formatMinor(amount, currency),
        currency,
        account_id: null,
        account_name: null,
        date: null,
        counterparty: null,
        description: optionalText(raw.description, 2000),
        category_id: expenseCategory?.id ?? null,
        category_name: expenseCategory?.name ?? null,
        name: optionalText(raw.name, 120),
        recurrence: null,
        period,
        notes: optionalText(raw.notes, 2000),
        duplicate_transactions: [],
      });
      continue;
    }
    const date = validDate(raw.date);
    if (date === null) {
      continue;
    }
    let account =
      typeof raw.account_id === "string"
        ? activeAccounts.find(
            (item) => item.id === raw.account_id && normalizeCurrency(item.currency) === currency,
          )
        : undefined;
    if (!account) {
      const matches = activeAccounts.filter(
        (item) => normalizeCurrency(item.currency) === currency,
      );
      if (matches.length === 1) {
        account = matches[0];
      }
    }
    if (!account) {
      continue;
    }
    const expectedKind = direction === "income" ? "income" : "expense";
    let category =
      typeof raw.category_id === "string" ? categoryById.get(raw.category_id) ?? null : null;
    if (category && category.kind !== expectedKind) {
      category = null;
    }
    const signedMinor = direction === "income" ? amount : -amount;
    const duplicates = transactions
      .filter(
        (item) =>
          !item.transfer_id &&
          item.date === date &&
          normalizeCurrency(item.currency) === currency &&
          Math.abs(item.amount_minor) === amount,
      )
      .slice(0, 5);
    finalized.push({
      kind: "create_transaction",
      direction,
      amount_minor: signedMinor,
      amount_formatted: formatMinor(signedMinor, currency),
      currency,
      account_id: account.id,
      account_name: account.name,
      date,
      counterparty: optionalText(raw.counterparty, 160),
      description: optionalText(raw.description, 2000),
      category_id: category?.id ?? null,
      category_name: category?.name ?? null,
      name: optionalText(raw.name, 120),
      recurrence: null,
      period: null,
      notes: optionalText(raw.notes, 2000),
      duplicate_transactions: duplicates,
    });
  }
  return finalized;
}

function attachmentInputs(
  input: AIAskInput,
): Array<{ media_type: AIAttachmentMediaType; data_base64: string }> {
  const attachments = Array.isArray(input.attachments) ? input.attachments : [];
  if (attachments.length > MAX_ATTACHMENTS) {
    throw new Error(`Up to ${MAX_ATTACHMENTS} attachments per message.`);
  }
  for (const attachment of attachments) {
    if (attachment.media_type === "application/pdf") {
      throw new Error(
        "PDF attachments are not supported in local mode yet. Attach an image instead.",
      );
    }
    if (!IMAGE_TYPES.has(attachment.media_type)) {
      throw new Error("Only JPEG, PNG or WebP images are supported locally.");
    }
    if (typeof attachment.data_base64 !== "string" || attachment.data_base64.trim() === "") {
      throw new Error("An attachment is empty.");
    }
    if (attachment.data_base64.length > MAX_ATTACHMENT_BASE64) {
      throw new Error("An attachment exceeds the 5 MiB limit.");
    }
  }
  return attachments.map((attachment) => ({
    media_type: attachment.media_type,
    data_base64: attachment.data_base64,
  }));
}

async function askLocal(
  profileId: string,
  profile: NativeProfile,
  rawInput: unknown,
  read: LocalAiRead,
): Promise<AIAskResponse> {
  if (!isRecord(rawInput)) {
    throw new Error("The ask payload must be a JSON object.");
  }
  const input = rawInput as unknown as AIAskInput;
  const providers = readProviders(profileId);
  const provider = selectedProvider(providers, input.provider_id);
  const questionText =
    typeof input.question === "string" && input.question.trim() !== ""
      ? input.question.trim()
      : "Register or analyze this attachment.";
  const images = attachmentInputs(input);
  if (typeof input.question === "string" && input.question.trim() === "" && images.length === 0) {
    throw new Error("Enter a question or attach a receipt.");
  }
  const ledger = await buildAskContext(profile, read);
  const modelName =
    typeof input.model === "string" && input.model.trim() !== ""
      ? input.model.trim()
      : provider.model;
  let answerText = "";
  let providerName: string = provider.provider;
  let responseModel = modelName;
  let usage: AIUsage = { input_tokens: 0, output_tokens: 0, total_tokens: 0 };
  let finishReason: string | null = null;
  let step: RawAskStep;

  try {
    if (provider.provider === "mock") {
      const mockStep = {
        answer: `(mock) ${questionText}`,
        insufficient_data: false,
        citations: {
          transaction_ids: ledger.recent.length > 0 ? [ledger.recent[0]?.id ?? ""] : [],
          aggregate_ids: ["month.net"],
        },
        proposed_actions: [],
      };
      answerText = mockStep.answer;
      step = mockStep;
      usage = {
        input_tokens: questionText.split(/\s+/).filter(Boolean).length,
        output_tokens: mockStep.answer.split(/\s+/).filter(Boolean).length,
        total_tokens:
          questionText.split(/\s+/).filter(Boolean).length +
          mockStep.answer.split(/\s+/).filter(Boolean).length,
      };
    } else {
      const messages: NativeAiMessage[] = [
        { role: "system", content: LOCAL_ASK_SYSTEM },
        ...arrayOf<AIAskHistoryMessage>(input.history).map(
          (entry): NativeAiMessage => ({
            role: entry.role === "assistant" ? "assistant" : "user",
            content: typeof entry.content === "string" ? entry.content : "",
          }),
        ),
        {
          role: "user",
          content: JSON.stringify({
            question: questionText,
            data: ledger.context,
          }),
          ...(images.length > 0
            ? {
                images: images.map((image) => ({
                  media_type: image.media_type,
                  data_base64: image.data_base64,
                })),
              }
            : {}),
        },
      ];
      const response = await nativeAiChat({
        provider_id: provider.id,
        provider: provider.provider,
        model: modelName,
        base_url: provider.base_url,
        messages,
        max_tokens: 3000,
        temperature: 0.2,
        response_schema: LOCAL_ASK_SCHEMA,
      });
      answerText = response.text;
      providerName = response.provider || provider.provider;
      responseModel = response.model || modelName;
      usage = {
        input_tokens: response.usage.input_tokens,
        output_tokens: response.usage.output_tokens,
        total_tokens: response.usage.total_tokens,
      };
      finishReason = response.finish_reason;
      step = parseAskStep(answerText, finishReason);
    }
  } catch (caught) {
    const message = nativeErrorMessage(caught);
    patchProviderRecord(profileId, provider.id, { last_error: message.slice(0, 255) });
    throw new Error(message);
  }

  const validTransactions = new Map(ledger.recent.map((item) => [item.id, item]));
  const citedTransactionIds = [...new Set(step.citations.transaction_ids)].filter((id) =>
    validTransactions.has(id),
  );
  const citedAggregateIds = [...new Set(step.citations.aggregate_ids)].filter((id) =>
    Object.prototype.hasOwnProperty.call(ledger.aggregates, id),
  );
  const proposedActions = finalizeProposedActions(
    step.proposed_actions,
    ledger.accounts,
    ledger.categories,
    ledger.allTransactions,
  );
  let insufficient = step.insufficient_data;
  let answer = step.answer;
  if (
    !insufficient &&
    citedTransactionIds.length === 0 &&
    citedAggregateIds.length === 0 &&
    proposedActions.length === 0
  ) {
    insufficient = true;
    answer = "I don't have enough data in your records to answer that.";
  }
  if (answer.trim() === "") {
    answer = "Review the draft and confirm to register it.";
  }
  patchProviderRecord(profileId, provider.id, {
    last_used_at: new Date().toISOString(),
    last_error: null,
  });
  const citations: AICitations = {
    transaction_ids: citedTransactionIds,
    aggregate_ids: citedAggregateIds,
  };
  const countLabel = (count: number, singular: string, plural: string) =>
    `${count} ${count === 1 ? singular : plural}`;
  let contextSummary =
    `${countLabel(ledger.accounts.length, "account", "accounts")}, ` +
    `month ${ledger.month}, ` +
    `${countLabel(ledger.budgets.length, "budget", "budgets")}, ` +
    `${countLabel(ledger.subscriptions.length, "subscription", "subscriptions")}, ` +
    `${countLabel(ledger.recent.length, "recent transaction", "recent transactions")}.`;
  if (proposedActions.length > 0) {
    contextSummary += ` ${countLabel(proposedActions.length, "draft", "drafts")} proposed.`;
  }
  return {
    answer,
    insufficient_data: insufficient,
    citations,
    cited_transactions: citedTransactionIds
      .map((id) => validTransactions.get(id))
      .filter((item): item is Transaction => item !== undefined),
    provider: providerName,
    model: responseModel,
    usage,
    context_summary: contextSummary,
    tools_used: [],
    proposed_actions: proposedActions,
  };
}

/**
 * Serves one `/v1/ai/...` request for a desktop local profile.
 *
 * Supported: status, providers CRUD/test and ask. Other AI endpoints (OCR,
 * summaries, categorize, framework parsing) remain unavailable in a
 * device-only profile with a local-only message.
 */
export async function handleLocalAiRequest(
  request: LocalAiRequestContext,
): Promise<unknown> {
  const segments = request.pathname.split("/").filter((segment) => segment !== "");
  if (segments[0] !== "v1" || segments[1] !== "ai") {
    throw new Error("Not a local AI request.");
  }
  const rest = segments.slice(2);
  const method = request.method.toUpperCase();
  const profileId = request.profile.profileId;

  if (rest.length === 1 && rest[0] === "status" && method === "GET") {
    return localStatus(profileId);
  }
  if (rest.length === 1 && rest[0] === "providers") {
    if (method === "GET") {
      return readProviders(profileId).map(publicProvider);
    }
    if (method === "POST") {
      return createProvider(profileId, request.body);
    }
  }
  if (rest.length === 2 && rest[0] === "providers") {
    const providerId = decodeURIComponent(rest[1] ?? "");
    if (method === "PATCH") {
      return updateProvider(profileId, providerId, request.body);
    }
    if (method === "DELETE") {
      await deleteProvider(profileId, providerId);
      return undefined;
    }
  }
  if (rest.length === 3 && rest[0] === "providers" && rest[2] === "test" && method === "POST") {
    return testProvider(profileId, decodeURIComponent(rest[1] ?? ""));
  }
  if (rest.length === 1 && rest[0] === "ask" && method === "POST") {
    return askLocal(profileId, request.profile, request.body, request.read);
  }
  throw new Error("This AI feature is not available in a device-only profile yet.");
}
