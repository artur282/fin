/**
 * HTTP client for the Fin API.
 *
 * The access token lives in a module variable only: never localStorage,
 * sessionStorage or a cookie readable from JavaScript. The refresh token is an
 * httpOnly cookie set by the server; this file asks for a new access token with
 * `POST /v1/auth/refresh` (`credentials: "include"`) and never sees the token.
 */

import type {
  AIAskInput,
  AIAskResponse,
  AICategorizeInput,
  AICategorizeResponse,
  AIOCRInput,
  AIOCRResponse,
  AIProvider,
  AIProviderCreateInput,
  AIProviderPatch,
  AIProviderTest,
  AIStatus,
  AISummaryInput,
  AISummaryResponse,
  Account,
  AccountBalance,
  AccountCreateInput,
  Allocation,
  AnomalyList,
  ApiErrorEnvelope,
  AuthResponse,
  Budget,
  BudgetCreateInput,
  BudgetPatch,
  BudgetPeriod,
  BudgetStatus,
  BudgetSuggestion,
  Category,
  CategoryCreateInput,
  CategoryUpdateInput,
  DataExport,
  DeleteAccountInput,
  Device,
  ForecastResponse,
  ForgotPasswordInput,
  FrameworkApplyResult,
  FrameworkDocument,
  FxRate,
  FxRateCreateInput,
  FxRatePatch,
  Goal,
  GoalCreateInput,
  GoalMilestone,
  GoalPatch,
  ImportCommitResponse,
  ImportMappingInferInput,
  ImportMappingInferResponse,
  ImportPdfPreviewInput,
  ImportPreviewInput,
  ImportPreviewResponse,
  ImportSummary,
  Investment,
  InvestmentList,
  MessageResponse,
  MonthlyReport,
  PlanVsReal,
  PlannedEvent,
  PlannedEventInput,
  PlanningSettings,
  Projection,
  RegisterResult,
  RegistrationStatus,
  Reminder,
  ResendVerificationEmailInput,
  ResetPasswordInput,
  Runway,
  Subscription,
  SubscriptionCreateInput,
  SubscriptionDetectionSummary,
  SubscriptionFilters,
  SubscriptionPatch,
  TokenPair,
  Transaction,
  TransactionCreateInput,
  TransactionUpdateInput,
  TransactionFilters,
  TransactionPage,
  TransferInput,
  TransferResult,
  User,
  UserUpdateInput,
  VerifyEmailInput,
} from "./types";

import { OfflineError, localRequestActive, offlineRequest } from "./offline";
import {
  nativeAvailable,
  nativeClearCredentials,
  nativeErrorMessage,
  nativeRefreshSession,
} from "./native";

const configuredBase = import.meta.env.VITE_API_URL ?? "";

/** Same origin by default, so `/v1/...` goes through Caddy or the Vite proxy. */
export const API_BASE_URL = configuredBase.replace(/\/+$/, "");

/**
 * The origin requests go to. It is the build-time base until a local desktop
 * profile connects to a server: that URL belongs to the session, like the
 * access token, and is dropped when the page reloads.
 */
let activeBaseUrl = API_BASE_URL;

/** The base URL the next request uses. */
export function getApiBaseUrl(): string {
  return activeBaseUrl;
}

/** Points the session at a server the user just connected. */
export function configureApiBaseUrl(url: string | null): void {
  activeBaseUrl = (url ?? API_BASE_URL).replace(/\/+$/, "");
}

const SESSION_EXPIRED_CODE = "unauthorized";

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly details: Record<string, unknown>;
  readonly requestId: string | null;

  constructor(
    status: number,
    code: string,
    message: string,
    details: Record<string, unknown> = {},
    requestId: string | null = null,
  ) {
    super(message);
    this.name = "ApiError";
    this.status = status;
    this.code = code;
    this.details = details;
    this.requestId = requestId;
  }
}

export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    return error.message;
  }
  if (error instanceof TypeError) {
    return "Could not reach the server. Check your connection and try again.";
  }
  if (error instanceof Error) {
    return error.message;
  }
  return "The request failed before the server answered. Check your connection and try again.";
}

export interface ErrorInfo {
  message: string;
  requestId: string | null;
}

export function describeError(error: unknown): ErrorInfo {
  return {
    message: errorMessage(error),
    requestId: error instanceof ApiError ? error.requestId : null,
  };
}

// --- in-memory session ----------------------------------------------------

type SessionListener = (accessToken: string | null) => void;

let accessToken: string | null = null;
const sessionListeners = new Set<SessionListener>();

export function getAccessToken(): string | null {
  return accessToken;
}

export function setAccessToken(token: string | null): void {
  if (accessToken === token) {
    return;
  }
  accessToken = token;
  for (const listener of [...sessionListeners]) {
    listener(token);
  }
}

export function subscribeSession(listener: SessionListener): () => void {
  sessionListeners.add(listener);
  return () => {
    sessionListeners.delete(listener);
  };
}

let refreshPromise: Promise<string> | null = null;

/**
 * Ask the server for a new access token.
 *
 * In a plain browser the httpOnly fin_refresh cookie authenticates the call,
 * so JavaScript never sees the refresh token. In the desktop shell the refresh
 * token lives in the OS keyring and the native command rotates it there; the
 * browser flow is untouched because the native bridge is absent in a browser.
 */
export function refreshAccessToken(): Promise<string> {
  refreshPromise ??= (async () => {
    if (nativeAvailable()) {
      try {
        const refreshed = await nativeRefreshSession();
        if (refreshed !== null) {
          configureApiBaseUrl(refreshed.baseUrl);
          setAccessToken(refreshed.accessToken);
          return refreshed.accessToken;
        }
        // No keyring session: this may be a browser-cookie login made inside
        // the desktop shell, so keep the unchanged cookie flow below.
      } catch (error) {
        setAccessToken(null);
        throw error;
      }
    }
    // No body: the server reads the httpOnly fin_refresh cookie when the body is
    // absent, so JavaScript never sees the refresh token.
    const response = await fetch(`${activeBaseUrl}/v1/auth/refresh`, {
      method: "POST",
      credentials: "include",
    });
    if (!response.ok) {
      setAccessToken(null);
      throw await readError(response);
    }
    const tokens = (await response.json()) as TokenPair;
    setAccessToken(tokens.access_token);
    return tokens.access_token;
  })().finally(() => {
    refreshPromise = null;
  });
  return refreshPromise;
}

let restorePromise: Promise<User | null> | null = null;

/** Restore a session on page load from the refresh cookie. Runs once per load. */
export function restoreSession(): Promise<User | null> {
  restorePromise ??= (async () => {
    try {
      await refreshAccessToken();
      return await request<User>("/v1/me", { retryAuth: false });
    } catch {
      setAccessToken(null);
      return null;
    }
  })();
  return restorePromise;
}

// --- request pipeline -----------------------------------------------------

interface RequestOptions {
  method?: string;
  body?: unknown;
  headers?: HeadersInit;
  signal?: AbortSignal;
  /** Set to false for auth calls that must not trigger the refresh flow. */
  retryAuth?: boolean;
}

async function readError(response: Response): Promise<ApiError> {
  let payload: ApiErrorEnvelope | null = null;
  try {
    payload = (await response.json()) as ApiErrorEnvelope;
  } catch {
    payload = null;
  }
  const detail = payload?.error;
  return new ApiError(
    response.status,
    detail?.code ?? "internal_error",
    detail?.message ?? `Request failed with status ${response.status}`,
    detail?.details ?? {},
    detail?.request_id ?? null,
  );
}

async function send(
  path: string,
  options: RequestOptions,
  token: string | null,
): Promise<Response> {
  const { body, headers, method, signal } = options;
  const requestHeaders = new Headers(headers);
  if (body !== undefined) {
    requestHeaders.set("Content-Type", "application/json");
  }
  if (token !== null) {
    requestHeaders.set("Authorization", `Bearer ${token}`);
  }
  return fetch(`${activeBaseUrl}${path}`, {
    method,
    headers: requestHeaders,
    body: body === undefined ? undefined : JSON.stringify(body),
    credentials: "include",
    signal,
  });
}

async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  // The local gate runs before any HTTP work. It opens in the desktop shell
  // when the profile is local (online or offline) and, for a server profile,
  // only while the browser reports no connection; a browser never opens it, so
  // its request pipeline is unchanged.
  if (await localRequestActive()) {
    try {
      return (await offlineRequest(path, options)) as T;
    } catch (error) {
      if (error instanceof ApiError || error instanceof OfflineError) {
        throw error;
      }
      // A native command rejection is a plain string; surface its message
      // instead of the generic "request failed before the server answered".
      throw new OfflineError(nativeErrorMessage(error));
    }
  }

  const { retryAuth = true } = options;
  let response = await send(path, options, accessToken);

  if (response.status === 401 && retryAuth) {
    const failure = await readError(response);
    if (failure.code !== SESSION_EXPIRED_CODE) {
      if (nativeAvailable()) {
        await nativeClearCredentials().catch(() => undefined);
      }
      throw failure;
    }
    try {
      const token = await refreshAccessToken();
      response = await send(path, options, token);
    } catch (error) {
      setAccessToken(null);
      throw error;
    }
  }

  if (!response.ok) {
    if (response.status === 401 && retryAuth && nativeAvailable()) {
      await nativeClearCredentials().catch(() => undefined);
    }
    throw await readError(response);
  }
  if (response.status === 204) {
    return undefined as T;
  }
  const text = await response.text();
  if (text === "") {
    return undefined as T;
  }
  return JSON.parse(text) as T;
}

function queryString(filters: TransactionFilters): string {
  const params = new URLSearchParams();
  if (filters.from) params.set("from", filters.from);
  if (filters.to) params.set("to", filters.to);
  if (filters.account_id) params.set("account_id", filters.account_id);
  if (filters.category_id) params.set("category_id", filters.category_id);
  if (filters.q) params.set("q", filters.q);
  if (filters.limit !== undefined) params.set("limit", String(filters.limit));
  if (filters.cursor) params.set("cursor", filters.cursor);
  const value = params.toString();
  return value === "" ? "" : `?${value}`;
}

// --- endpoints ------------------------------------------------------------

export const api = {
  restoreSession,

  async login(input: { email: string; password: string }): Promise<AuthResponse> {
    const result = await request<AuthResponse>("/v1/auth/login", {
      method: "POST",
      body: {
        email: input.email,
        password: input.password,
        device_name: "Web browser",
        platform: "web",
      },
      retryAuth: false,
    });
    setAccessToken(result.tokens.access_token);
    return result;
  },

  registrationStatus(): Promise<RegistrationStatus> {
    return request<RegistrationStatus>("/v1/auth/registration-status", {
      retryAuth: false,
    });
  },

  async register(input: {
    email: string;
    password: string;
    base_currency: string;
  }): Promise<RegisterResult> {
    const result = await request<AuthResponse | User>("/v1/auth/register", {
      method: "POST",
      body: input,
      retryAuth: false,
    });
    if ("tokens" in result && result.tokens.access_token) {
      setAccessToken(result.tokens.access_token);
      return { user: result.user, authenticated: true };
    }
    const user = result as User;
    return { user, authenticated: false };
  },

  forgotPassword(input: ForgotPasswordInput): Promise<MessageResponse> {
    return request<MessageResponse>("/v1/auth/password/forgot", {
      method: "POST",
      body: input,
      retryAuth: false,
    });
  },

  resetPassword(input: ResetPasswordInput): Promise<void> {
    return request<void>("/v1/auth/password/reset", {
      method: "POST",
      body: input,
      retryAuth: false,
    });
  },

  verifyEmail(input: VerifyEmailInput): Promise<void> {
    return request<void>("/v1/auth/email/verify", {
      method: "POST",
      body: input,
      retryAuth: false,
    });
  },

  resendVerificationEmail(input: ResendVerificationEmailInput): Promise<MessageResponse> {
    return request<MessageResponse>("/v1/auth/email/resend", {
      method: "POST",
      body: input,
      retryAuth: false,
    });
  },

  async logout(): Promise<void> {
    try {
      await request<void>("/v1/auth/logout", { method: "POST" });
    } finally {
      setAccessToken(null);
      if (nativeAvailable()) {
        await nativeClearCredentials().catch(() => undefined);
      }
    }
  },

  me(): Promise<User> {
    return request<User>("/v1/me");
  },

  updateMe(input: UserUpdateInput): Promise<User> {
    return request<User>("/v1/me", { method: "PATCH", body: input });
  },

  devices(): Promise<Device[]> {
    return request<Device[]>("/v1/devices");
  },

  revokeDevice(id: string): Promise<void> {
    return request<void>(`/v1/devices/${encodeURIComponent(id)}`, { method: "DELETE" });
  },

  exportData(): Promise<DataExport> {
    return request<DataExport>("/v1/export");
  },

  deleteAccount(input: DeleteAccountInput): Promise<void> {
    return request<void>("/v1/me", { method: "DELETE", body: input });
  },

  accounts(): Promise<Account[]> {
    return request<Account[]>("/v1/accounts?include_archived=true");
  },

  accountBalances(includeArchived = false): Promise<AccountBalance[]> {
    return request<AccountBalance[]>(
      `/v1/accounts/balances?include_archived=${includeArchived ? "true" : "false"}`,
    );
  },

  createAccount(input: AccountCreateInput): Promise<Account> {
    return request<Account>("/v1/accounts", { method: "POST", body: input });
  },

  archiveAccount(id: string): Promise<Account> {
    return request<Account>(`/v1/accounts/${encodeURIComponent(id)}`, {
      method: "PATCH",
      body: { archived: true },
    });
  },

  categories(): Promise<Category[]> {
    return request<Category[]>("/v1/categories");
  },

  createCategory(input: CategoryCreateInput): Promise<Category> {
    return request<Category>("/v1/categories", { method: "POST", body: input });
  },

  updateCategory(id: string, input: CategoryUpdateInput): Promise<Category> {
    return request<Category>(`/v1/categories/${encodeURIComponent(id)}`, {
      method: "PATCH",
      body: input,
    });
  },

  deleteCategory(id: string): Promise<void> {
    return request<void>(`/v1/categories/${encodeURIComponent(id)}`, {
      method: "DELETE",
    });
  },

  expenseCategories(): Promise<Category[]> {
    return request<Category[]>("/v1/categories?kind=expense");
  },

  subscriptions(filters: SubscriptionFilters = {}): Promise<Subscription[]> {
    const params = new URLSearchParams();
    if (filters.status) params.set("status", filters.status);
    if (filters.renewing_days !== undefined) {
      params.set("renewing_days", String(filters.renewing_days));
    }
    const value = params.toString();
    return request<Subscription[]>(`/v1/subscriptions${value === "" ? "" : `?${value}`}`);
  },

  detectSubscriptions(): Promise<SubscriptionDetectionSummary> {
    return request<SubscriptionDetectionSummary>("/v1/subscriptions/detect", {
      method: "POST",
    });
  },

  createSubscription(input: SubscriptionCreateInput): Promise<Subscription> {
    return request<Subscription>("/v1/subscriptions", { method: "POST", body: input });
  },

  updateSubscription(id: string, patch: SubscriptionPatch): Promise<Subscription> {
    return request<Subscription>(`/v1/subscriptions/${encodeURIComponent(id)}`, {
      method: "PATCH",
      body: patch,
    });
  },

  deleteSubscription(id: string): Promise<void> {
    return request<void>(`/v1/subscriptions/${encodeURIComponent(id)}`, {
      method: "DELETE",
    });
  },

  budgets(period?: BudgetPeriod): Promise<Budget[]> {
    return request<Budget[]>(`/v1/budgets${period ? `?period=${period}` : ""}`);
  },

  budgetStatus(month: string, period?: BudgetPeriod): Promise<BudgetStatus[]> {
    const params = new URLSearchParams({ month });
    if (period) params.set("period", period);
    return request<BudgetStatus[]>(`/v1/budgets/status?${params.toString()}`);
  },

  createBudget(input: BudgetCreateInput): Promise<Budget> {
    return request<Budget>("/v1/budgets", { method: "POST", body: input });
  },

  updateBudget(id: string, patch: BudgetPatch): Promise<Budget> {
    return request<Budget>(`/v1/budgets/${encodeURIComponent(id)}`, {
      method: "PATCH",
      body: patch,
    });
  },

  deleteBudget(id: string): Promise<void> {
    return request<void>(`/v1/budgets/${encodeURIComponent(id)}`, { method: "DELETE" });
  },

  goals(): Promise<Goal[]> {
    return request<Goal[]>("/v1/goals");
  },

  createGoal(input: GoalCreateInput): Promise<Goal> {
    return request<Goal>("/v1/goals", { method: "POST", body: input });
  },

  updateGoal(id: string, patch: GoalPatch): Promise<Goal> {
    return request<Goal>(`/v1/goals/${encodeURIComponent(id)}`, {
      method: "PATCH",
      body: patch,
    });
  },

  deleteGoal(id: string): Promise<void> {
    return request<void>(`/v1/goals/${encodeURIComponent(id)}`, { method: "DELETE" });
  },

  fxRates(): Promise<FxRate[]> {
    return request<FxRate[]>("/v1/fx-rates");
  },

  createFxRate(input: FxRateCreateInput): Promise<FxRate> {
    return request<FxRate>("/v1/fx-rates", { method: "POST", body: input });
  },

  updateFxRate(id: string, patch: FxRatePatch): Promise<FxRate> {
    return request<FxRate>(`/v1/fx-rates/${encodeURIComponent(id)}`, {
      method: "PATCH",
      body: patch,
    });
  },

  deleteFxRate(id: string): Promise<void> {
    return request<void>(`/v1/fx-rates/${encodeURIComponent(id)}`, { method: "DELETE" });
  },

  aiSummary(input: AISummaryInput): Promise<AISummaryResponse> {
    return request<AISummaryResponse>("/v1/ai/summary", {
      method: "POST",
      body: input,
    });
  },

  budgetSuggestions(months = 3): Promise<BudgetSuggestion[]> {
    return request<BudgetSuggestion[]>(`/v1/budgets/suggestions?months=${months}`);
  },

  anomalies(explain = false): Promise<AnomalyList> {
    return request<AnomalyList>(`/v1/anomalies${explain ? "?explain=true" : ""}`);
  },

  monthlyReport(month: string, currency?: string): Promise<MonthlyReport> {
    const params = new URLSearchParams({ month });
    if (currency) params.set("currency", currency);
    return request<MonthlyReport>(`/v1/reports/monthly?${params.toString()}`);
  },

  forecast(months: number, currency?: string): Promise<ForecastResponse> {
    const params = new URLSearchParams({ months: String(months) });
    if (currency) params.set("currency", currency);
    return request<ForecastResponse>(`/v1/forecast?${params.toString()}`);
  },

  inferImportMapping(input: ImportMappingInferInput): Promise<ImportMappingInferResponse> {
    return request<ImportMappingInferResponse>("/v1/imports/infer-mapping", {
      method: "POST",
      body: input,
    });
  },

  previewImport(input: ImportPreviewInput): Promise<ImportPreviewResponse> {
    return request<ImportPreviewResponse>("/v1/imports/preview", {
      method: "POST",
      body: input,
    });
  },

  previewPdfImport(input: ImportPdfPreviewInput): Promise<ImportPreviewResponse> {
    return request<ImportPreviewResponse>("/v1/imports/preview-pdf", {
      method: "POST",
      body: input,
    });
  },

  commitImport(id: string): Promise<ImportCommitResponse> {
    return request<ImportCommitResponse>(
      `/v1/imports/${encodeURIComponent(id)}/commit`,
      { method: "POST" },
    );
  },

  imports(): Promise<ImportSummary[]> {
    return request<ImportSummary[]>("/v1/imports");
  },

  getImport(id: string): Promise<ImportSummary> {
    return request<ImportSummary>(`/v1/imports/${encodeURIComponent(id)}`);
  },

  transactions(filters: TransactionFilters = {}): Promise<TransactionPage> {
    return request<TransactionPage>(`/v1/transactions${queryString(filters)}`);
  },

  createTransaction(input: TransactionCreateInput): Promise<Transaction> {
    return request<Transaction>("/v1/transactions", { method: "POST", body: input });
  },

  updateTransaction(
    id: string,
    input: TransactionUpdateInput,
  ): Promise<Transaction> {
    return request<Transaction>(`/v1/transactions/${encodeURIComponent(id)}`, {
      method: "PATCH",
      body: input,
    });
  },

  deleteTransaction(id: string): Promise<void> {
    return request<void>(`/v1/transactions/${encodeURIComponent(id)}`, {
      method: "DELETE",
    });
  },

  aiStatus(): Promise<AIStatus> {
    return request<AIStatus>("/v1/ai/status");
  },

  aiProviders(): Promise<AIProvider[]> {
    return request<AIProvider[]>("/v1/ai/providers");
  },

  createAIProvider(input: AIProviderCreateInput): Promise<AIProvider> {
    return request<AIProvider>("/v1/ai/providers", { method: "POST", body: input });
  },

  updateAIProvider(id: string, patch: AIProviderPatch): Promise<AIProvider> {
    return request<AIProvider>(`/v1/ai/providers/${encodeURIComponent(id)}`, {
      method: "PATCH",
      body: patch,
    });
  },

  deleteAIProvider(id: string): Promise<void> {
    return request<void>(`/v1/ai/providers/${encodeURIComponent(id)}`, {
      method: "DELETE",
    });
  },

  testAIProvider(id: string): Promise<AIProviderTest> {
    return request<AIProviderTest>(
      `/v1/ai/providers/${encodeURIComponent(id)}/test`,
      { method: "POST" },
    );
  },

  askAI(input: AIAskInput): Promise<AIAskResponse> {
    return request<AIAskResponse>("/v1/ai/ask", { method: "POST", body: input });
  },

  categorizeAI(input: AICategorizeInput): Promise<AICategorizeResponse> {
    return request<AICategorizeResponse>("/v1/ai/categorize", {
      method: "POST",
      body: input,
    });
  },

  ocrReceipt(input: AIOCRInput): Promise<AIOCRResponse> {
    return request<AIOCRResponse>("/v1/ai/ocr", { method: "POST", body: input });
  },


  createTransfer(input: TransferInput): Promise<TransferResult> {
    return request<TransferResult>("/v1/transfers", { method: "POST", body: input });
  },

  deleteTransfer(id: string): Promise<void> {
    return request<void>(`/v1/transfers/${encodeURIComponent(id)}`, { method: "DELETE" });
  },

  plannedEvents(filters: Record<string, string> = {}): Promise<PlannedEvent[]> {
    return request<PlannedEvent[]>(`/v1/planned-events${queryString(filters)}`);
  },

  createPlannedEvent(input: PlannedEventInput): Promise<PlannedEvent> {
    return request<PlannedEvent>("/v1/planned-events", { method: "POST", body: input });
  },

  updatePlannedEvent(id: string, patch: Partial<PlannedEventInput>): Promise<PlannedEvent> {
    return request<PlannedEvent>(`/v1/planned-events/${encodeURIComponent(id)}`, { method: "PATCH", body: patch });
  },

  deletePlannedEvent(id: string): Promise<void> {
    return request<void>(`/v1/planned-events/${encodeURIComponent(id)}`, { method: "DELETE" });
  },

  settlePlannedEvent(id: string): Promise<PlannedEvent> {
    return request<PlannedEvent>(`/v1/planned-events/${encodeURIComponent(id)}/settle`, { method: "POST" });
  },

  postPlannedEvent(id: string): Promise<PlannedEvent> {
    return request<PlannedEvent>(`/v1/planned-events/${encodeURIComponent(id)}/post`, { method: "POST" });
  },

  planningProjection(to: string, scenario = "base"): Promise<Projection> {
    return request<Projection>(`/v1/planning/projection?to=${encodeURIComponent(to)}&scenario=${encodeURIComponent(scenario)}`);
  },

  planVsReal(from: string, to: string, currency?: string, scenario = "base"): Promise<PlanVsReal> {
    const params = new URLSearchParams({ from, to, scenario });
    if (currency) params.set("currency", currency);
    return request<PlanVsReal>(`/v1/planning/plan-vs-real?${params.toString()}`);
  },

  planningSettings(): Promise<PlanningSettings> {
    return request<PlanningSettings>("/v1/planning/settings");
  },

  updatePlanningSettings(input: Partial<PlanningSettings>): Promise<PlanningSettings> {
    return request<PlanningSettings>("/v1/planning/settings", { method: "PATCH", body: input });
  },

  allocation(month: string, currency?: string): Promise<Allocation> {
    const params = new URLSearchParams({ month });
    if (currency) params.set("currency", currency);
    return request<Allocation>(`/v1/planning/allocation?${params.toString()}`);
  },

  runway(currency?: string): Promise<Runway> {
    const params = currency ? `?currency=${encodeURIComponent(currency)}` : "";
    return request<Runway>(`/v1/planning/runway${params}`);
  },

  updateCategoryBucket(id: string, bucket: "needs" | "wants" | "savings" | null): Promise<Category> {
    return request<Category>(`/v1/categories/${encodeURIComponent(id)}`, { method: "PATCH", body: { bucket } });
  },

  goalMilestones(goalId: string): Promise<GoalMilestone[]> {
    return request<GoalMilestone[]>(`/v1/goals/${encodeURIComponent(goalId)}/milestones`);
  },

  createGoalMilestone(goalId: string, input: { name: string; target_minor: number; target_date?: string | null }): Promise<GoalMilestone> {
    return request<GoalMilestone>(`/v1/goals/${encodeURIComponent(goalId)}/milestones`, { method: "POST", body: input });
  },

  deleteGoalMilestone(goalId: string, milestoneId: string): Promise<void> {
    return request<void>(`/v1/goals/${encodeURIComponent(goalId)}/milestones/${encodeURIComponent(milestoneId)}`, { method: "DELETE" });
  },

  reminders(): Promise<Reminder[]> {
    return request<Reminder[]>("/v1/reminders");
  },

  createReminder(input: { title: string; due_date: string; cadence?: Reminder["cadence"]; notes?: string | null }): Promise<Reminder> {
    return request<Reminder>("/v1/reminders", { method: "POST", body: input });
  },

  completeReminder(id: string): Promise<Reminder> {
    return request<Reminder>(`/v1/reminders/${encodeURIComponent(id)}/complete`, { method: "POST" });
  },

  deleteReminder(id: string): Promise<void> {
    return request<void>(`/v1/reminders/${encodeURIComponent(id)}`, { method: "DELETE" });
  },

  investments(): Promise<InvestmentList> {
    return request<InvestmentList>("/v1/investments");
  },

  createInvestment(input: { name: string; symbol?: string | null; asset_class: Investment["asset_class"]; invested_minor: number; current_value_minor: number; currency: string; notes?: string | null }): Promise<Investment> {
    return request<Investment>("/v1/investments", { method: "POST", body: input });
  },

  deleteInvestment(id: string): Promise<void> {
    return request<void>(`/v1/investments/${encodeURIComponent(id)}`, { method: "DELETE" });
  },

  parseFramework(input: { filename: string; content: string }): Promise<FrameworkDocument> {
    return request<FrameworkDocument>("/v1/ai/framework/parse", { method: "POST", body: input });
  },

  latestFramework(): Promise<FrameworkDocument> {
    return request<FrameworkDocument>("/v1/ai/framework/latest");
  },

  applyFramework(id: string, input: Record<string, boolean> = {}): Promise<FrameworkApplyResult> {
    return request<FrameworkApplyResult>(`/v1/ai/framework/${encodeURIComponent(id)}/apply`, { method: "POST", body: input });
  },
};
