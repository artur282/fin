/** Shapes mirroring apps/fin-api/src/fin_api/schemas.py. */

export type AccountType = "checking" | "savings" | "cash" | "credit_card" | "loan" | "other";
export type CategoryKind = "income" | "expense" | "transfer";

export interface User {
  id: string;
  email: string;
  base_currency: string;
  /** Optional for test/legacy fixtures; absence is treated as completed English. */
  preferred_language?: string;
  onboarding_completed?: boolean;
  created_at: string;
}

export interface UserUpdateInput {
  preferred_language?: "en" | "es";
  base_currency?: string;
  onboarding_completed?: boolean;
}

export interface TokenPair {
  access_token: string;
  refresh_token: string;
  token_type: string;
  expires_in: number;
}

export interface AuthResponse {
  user: User;
  tokens: TokenPair;
}

export interface RegistrationStatus {
  registration_open: boolean;
  single_user: boolean;
}

export interface RegisterResult {
  user: User;
  authenticated: boolean;
}

export interface MessageResponse {
  message: string;
}

export interface ForgotPasswordInput {
  email: string;
}

export interface ResetPasswordInput {
  token: string;
  new_password: string;
}

export interface VerifyEmailInput {
  token: string;
}

export interface ResendVerificationEmailInput {
  email: string;
}

export interface Device {
  id: string;
  name: string;
  platform: string;
  created_at: string;
  last_seen_at: string;
  revoked_at: string | null;
}

export interface Account {
  id: string;
  name: string;
  type: string;
  currency: string;
  institution: string | null;
  opening_balance_minor: number;
  archived_at: string | null;
  version: number;
  created_at: string;
  updated_at: string;
}

export interface AccountBalance {
  account_id: string;
  name: string;
  currency: string;
  balance_minor: number;
}

export interface AccountCreateInput {
  name: string;
  type: AccountType;
  currency: string;
  institution?: string | null;
  opening_balance_minor?: number;
}

export interface Category {
  bucket?: "needs" | "wants" | "savings" | null;
  id: string;
  parent_id: string | null;
  name: string;
  kind: string;
  color: string | null;
  version: number;
  created_at: string;
  updated_at: string;
}

export interface Transaction {
  id: string;
  account_id: string;
  date: string;
  amount_minor: number;
  currency: string;
  counterparty: string | null;
  description: string | null;
  category_id: string | null;
  notes: string | null;
  source: string;
  external_id: string | null;
  transfer_id?: string | null;
  version: number;
  created_at: string;
  updated_at: string;
}

export interface TransactionPage {
  items: Transaction[];
  next_cursor: string | null;
}

export interface TransactionFilters {
  from?: string;
  to?: string;
  account_id?: string;
  category_id?: string;
  q?: string;
  limit?: number;
  cursor?: string;
}

export interface TransactionCreateInput {
  account_id: string;
  date: string;
  amount_minor: number;
  currency: string;
  counterparty?: string | null;
  description?: string | null;
  category_id?: string | null;
}

export interface TransactionUpdateInput {
  account_id?: string;
  date?: string;
  amount_minor?: number;
  currency?: string;
  counterparty?: string | null;
  description?: string | null;
  category_id?: string | null;
}

export interface CategoryCreateInput {
  name: string;
  kind: "expense" | "income";
  bucket?: "needs" | "wants" | "savings" | null;
  parent_id?: string | null;
  color?: string | null;
}

export interface CategoryUpdateInput {
  name?: string;
  kind?: "expense" | "income";
  bucket?: "needs" | "wants" | "savings" | null;
  parent_id?: string | null;
}

export interface ApiErrorEnvelope {
  error: {
    code: string;
    message: string;
    details: Record<string, unknown>;
    request_id: string | null;
  };
}

// --- subscriptions --------------------------------------------------------

export type SubscriptionCadence = "weekly" | "monthly" | "quarterly" | "yearly";
export type SubscriptionStatus = "detected" | "confirmed" | "ignored" | "cancelled";

export type SubscriptionDirection = "expense" | "income";

export interface Subscription {
  id: string;
  merchant: string;
  amount_minor: number;
  currency: string;
  cadence: string;
  next_renewal: string;
  status: string;
  confidence: number;
  direction?: SubscriptionDirection;
  version: number;
  created_at: string;
  updated_at: string;
}

export interface SubscriptionFilters {
  status?: SubscriptionStatus;
  renewing_days?: number;
}

export interface SubscriptionDetectionSummary {
  detected: number;
  updated: number;
  skipped: number;
}

export interface SubscriptionCreateInput {
  merchant: string;
  amount_minor: number;
  currency: string;
  cadence: SubscriptionCadence;
  next_renewal: string;
  status?: SubscriptionStatus;
  confidence?: number;
  direction?: SubscriptionDirection;
}

export interface SubscriptionPatch {
  status?: SubscriptionStatus;
  amount_minor?: number;
  merchant?: string;
  currency?: string;
  cadence?: SubscriptionCadence;
  next_renewal?: string;
  direction?: SubscriptionDirection;
  confidence?: number;
}

// --- budgets ---------------------------------------------------------------

export type BudgetPeriod = "week" | "month" | "quarter" | "year";
export type BudgetAlert = "ok" | "warning" | "over";

export interface Budget {
  id: string;
  category_id: string | null;
  period: string;
  amount_minor: number;
  currency: string;
  rollover: boolean;
  version: number;
  created_at: string;
  updated_at: string;
}

export interface AppliedFxRate {
  from_currency: string;
  to_currency: string;
  rate_date: string;
  rate_micros: number;
  reciprocal: boolean;
}

export interface BudgetStatus {
  budget_id: string;
  category_id: string | null;
  category_name: string | null;
  currency: string;
  period: string;
  window_start: string;
  window_end: string;
  amount_minor: number;
  spent_minor: number;
  remaining_minor: number;
  percent: number;
  alert: BudgetAlert;
  converted_transactions: number;
  excluded_transactions: number;
  applied_rates: AppliedFxRate[];
}

export interface BudgetCreateInput {
  category_id: string | null;
  period: BudgetPeriod;
  amount_minor: number;
  currency: string;
  rollover: boolean;
}

export interface BudgetPatch {
  category_id?: string | null;
  period?: BudgetPeriod;
  amount_minor?: number;
  currency?: string;
  rollover?: boolean;
}

// --- goals ----------------------------------------------------------------

export interface Goal {
  id: string;
  name: string;
  target_minor: number;
  currency: string;
  target_date: string;
  account_id: string | null;
  progress_minor: number;
  priority?: number;
  required_monthly_minor?: number;
  months_left?: number;
  buffer_minor?: number;
  version: number;
  created_at: string;
  updated_at: string;
}

export interface GoalCreateInput {
  name: string;
  target_minor: number;
  currency: string;
  target_date: string;
  account_id: string | null;
  priority?: number;
}

export interface GoalPatch {
  name?: string;
  target_minor?: number;
  currency?: string;
  target_date?: string;
  account_id?: string | null;
  priority?: number;
}

// --- fx rates -------------------------------------------------------------

export interface FxRate {
  id: string;
  from_currency: string;
  to_currency: string;
  rate_date: string;
  rate_micros: number;
  source?: string;
  version: number;
  created_at: string;
  updated_at: string;
}

export interface FxRateCreateInput {
  from_currency: string;
  to_currency: string;
  rate_date: string;
  rate_micros: number;
  source?: string;
}

export interface FxRatePatch {
  from_currency?: string;
  to_currency?: string;
  rate_date?: string;
  rate_micros?: number;
  source?: string;
}

// --- reports and forecast -------------------------------------------------

export interface ReportCategoryTotal {
  category_id: string | null;
  name: string;
  amount_minor: number;
}

export interface ReportCounterpartyTotal {
  counterparty: string;
  amount_minor: number;
}

export interface ReportSubscriptionSummary {
  count: number;
  monthly_minor: number;
}

export interface MonthlyReport {
  month: string;
  currency: string;
  income_minor: number;
  expenses_minor: number;
  net_minor: number;
  top_categories: ReportCategoryTotal[];
  top_counterparties: ReportCounterpartyTotal[];
  subscriptions: ReportSubscriptionSummary;
  budget_variance: BudgetStatus[];
  excluded_transactions: number;
  note: string;
  converted_transactions: number;
  applied_rates: AppliedFxRate[];
}

export interface ForecastRenewal {
  subscription_id: string;
  merchant: string;
  amount_minor: number;
  expected_date: string;
}

export interface ForecastMonth {
  month: string;
  expected_income_minor: number;
  expected_expenses_minor: number;
  expected_net_minor: number;
  lower_minor: number;
  upper_minor: number;
  renewals: ForecastRenewal[];
}

export interface ForecastResponse {
  currency: string;
  method: string;
  based_on_months: number;
  months: ForecastMonth[];
  converted_transactions: number;
  excluded_transactions: number;
  applied_rates: AppliedFxRate[];
}

// --- imports --------------------------------------------------------------

export interface ImportMappingInput {
  delimiter: string;
  date_column: string;
  amount_column: string;
  description_column: string | null;
  counterparty_column: string | null;
  currency_column: string | null;
  external_id_column: string | null;
  date_format: string;
  normalize_counterparty?: boolean;
}

export interface ImportMappingInferInput {
  filename: string;
  content?: string;
  content_base64?: string;
}

export interface ImportMappingInferResponse {
  mapping: ImportMappingInput;
  source: "rules" | "ai";
  confidence: number;
  columns: string[];
}

export interface ImportPreviewInput {
  account_id: string;
  filename: string;
  content: string;
  mapping: ImportMappingInput;
}

export interface ImportPdfPreviewInput {
  account_id: string;
  filename: string;
  content_base64: string;
  mapping: ImportMappingInput;
}

export interface ImportRow {
  row_index: number;
  date: string | null;
  amount_minor: number | null;
  currency: string | null;
  counterparty: string | null;
  description: string | null;
  external_id: string | null;
  duplicate: boolean;
  error: string | null;
}

export interface ImportPreviewResponse {
  import_id: string;
  rows: ImportRow[];
  rows_ok: number;
  rows_error: number;
  duplicates: number;
}

export interface ImportCommitResponse {
  import_id: string;
  created: number;
  skipped: number;
  errors: number;
  status: string;
}

export interface ImportSummary {
  id: string;
  account_id: string;
  filename: string;
  status: string;
  rows_ok: number;
  rows_error: number;
  created_at: string;
  committed_at: string | null;
  file_hash: string | null;
  source_format: "csv" | "pdf";
}

// --- AI gateway -----------------------------------------------------------

export type AIProviderName =
  | "mock"
  | "openai"
  | "anthropic"
  | "gemini"
  | "openrouter"
  | "groq"
  | "deepseek"
  | "mistral"
  | "together"
  | "opencode";

export interface AIStatus {
  available: boolean;
  providers: number;
  master_key: boolean;
  /** True when the providers live in the desktop local profile, not a server. */
  local?: boolean;
}

export interface AIProvider {
  id: string;
  provider: string;
  model: string;
  base_url: string | null;
  enabled: boolean;
  last_used_at: string | null;
  last_error: string | null;
  created_at: string;
  updated_at: string;
}

export interface AIProviderCreateInput {
  provider: AIProviderName;
  model: string;
  api_key?: string;
  base_url?: string;
  enabled?: boolean;
}

export interface AIProviderPatch {
  model?: string;
  api_key?: string;
  base_url?: string | null;
  enabled?: boolean;
}

export interface AIProviderTest {
  provider: string;
  ok: boolean;
  message: string;
}

export interface AICitations {
  transaction_ids: string[];
  aggregate_ids: string[];
}

export interface AIUsage {
  input_tokens: number;
  output_tokens: number;
  total_tokens: number;
  estimated_cost_micros?: number;
}

export type AIAttachmentMediaType =
  | "image/jpeg"
  | "image/png"
  | "image/webp"
  | "application/pdf";

export interface AIAskAttachmentInput {
  filename: string;
  media_type: AIAttachmentMediaType;
  data_base64: string;
}

export interface AIAskHistoryMessage {
  role: "user" | "assistant";
  content: string;
}

export interface AIAskInput {
  question: string;
  provider_id?: string;
  model?: string;
  history?: AIAskHistoryMessage[];
  attachments?: AIAskAttachmentInput[];
}

export interface AIProposedAction {
  kind:
    | "create_transaction"
    | "create_planned_event"
    | "create_subscription"
    | "create_goal"
    | "create_budget"
    | "create_account"
    | "create_category";
  direction: "income" | "expense";
  amount_minor: number;
  amount_formatted: string;
  currency: string;
  account_id: string | null;
  account_name: string | null;
  date: string | null;
  counterparty: string | null;
  description: string | null;
  category_id: string | null;
  category_name: string | null;
  name: string | null;
  recurrence: string | null;
  period?: string | null;
  notes: string | null;
  duplicate_transactions?: Transaction[];
  account_type?: string | null;
  bucket?: string | null;
}

export interface AIAskResponse {
  answer: string;
  insufficient_data: boolean;
  citations: AICitations;
  cited_transactions: Transaction[];
  provider: string;
  model: string;
  usage: AIUsage;
  context_summary: string;
  tools_used?: string[];
  proposed_actions?: AIProposedAction[];
}

export interface AIOCRInput {
  image_base64: string;
  provider_id?: string;
  model?: string;
}

export interface AIOCRResponse {
  merchant: string;
  date: string;
  amount_minor: number;
  currency: string;
  direction?: "expense" | "income";
  provider: string;
  model: string;
  usage: AIUsage;
  suggested_category_id?: string | null;
  suggested_category_name?: string | null;
  suggested_category_confidence?: number;
  suggested_category_source?: AICategorizeSource;
  duplicate_transactions?: Transaction[];
}

export type AICategorizeSource = "rule" | "history" | "ai" | "none";

export interface AICategorizeInput {
  transaction_id: string;
  apply?: boolean;
}

export interface AICategorizeResponse {
  transaction_id: string;
  category_id: string | null;
  category_name: string | null;
  confidence: number;
  source: AICategorizeSource;
  applied: boolean;
}


// --- data export and deletion ---------------------------------------------

export interface DataExport {
  schema_version: number;
  exported_at: string;
  user: User;
  accounts: Account[];
  categories: Category[];
  transactions: Transaction[];
  subscriptions: Subscription[];
  budgets: Budget[];
  goals: Goal[];
  fx_rates: FxRate[];
}

export interface DeleteAccountInput {
  password: string;
  confirm: string;
}

/**
 * The plaintext `fin-local-backup` v1 document a local profile exports.
 *
 * Each array is the server `*Out` projection in snake_case: the entity fields,
 * `version`, `created_at` and `updated_at`, ordered by `(created_at, id)`. It
 * carries no tombstone, token or `user` object, and it is plaintext financial
 * data.
 */
export interface LocalBackupDocument {
  app: "fin";
  kind: "fin-local-backup";
  schema_version: 1;
  exported_at: string;
  app_version: string;
  profile: {
    profile_id: string;
    base_currency: string;
  };
  accounts: Account[];
  categories: Category[];
  transactions: Transaction[];
  subscriptions: Subscription[];
  budgets: Budget[];
  goals: Goal[];
  fx_rates?: FxRate[];
}

/**
 * The portable v2 encrypted envelope shared with Android (S1).
 *
 * The plaintext inside is the v1 document above, encrypted with AES-256-GCM
 * under PBKDF2-HMAC-SHA256 (600000 iterations, 16-byte salt, 12-byte nonce,
 * AAD `fin-local-backup:v2`). A lost passphrase cannot be recovered.
 */
export interface LocalEncryptedBackupDocument {
  kind: "fin-local-backup";
  schema_version: 2;
  encryption: {
    alg: "AES-256-GCM";
    kdf: "PBKDF2-HMAC-SHA256";
    iterations: 600000;
    salt: string;
    nonce: string;
  };
  ciphertext: string;
}

/** A backup file exported by either client: plaintext v1 or encrypted v2. */
export type LocalBackupFile = LocalBackupDocument | LocalEncryptedBackupDocument;


// --- insights -------------------------------------------------------------

export type AnomalyType = "duplicate" | "unusual_amount" | "subscription_price_change";

export interface Anomaly {
  id: string;
  type: AnomalyType;
  severity: "info" | "warning";
  title: string;
  detail: string;
  transaction_ids: string[];
  subscription_id: string | null;
  amount_minor: number | null;
  currency: string | null;
  date: string | null;
}

export interface AnomalyList {
  anomalies: Anomaly[];
  summary: string;
  ai_summary: string | null;
  generated_at: string;
}


export interface AISummaryInput {
  month?: string;
  currency?: string;
  provider_id?: string;
  model?: string;
}

export interface AISummaryResponse {
  month: string;
  currency: string;
  narrative: string;
  key_points: string[];
  generated_by: "deterministic" | "ai";
  provider: string | null;
  model: string | null;
  usage: AIUsage | null;
}

export interface BudgetSuggestion {
  category_id: string;
  category_name: string;
  currency: string;
  months_considered: number;
  months_with_spending: number;
  average_minor: number;
  suggested_amount_minor: number;
  existing_budget_id: string | null;
}


// --- transfers / planning / framework (#82) --------------------------------

export interface TransferInput {
  from_account_id: string;
  to_account_id: string;
  date: string;
  amount_minor: number;
  to_amount_minor?: number | null;
  description?: string | null;
  notes?: string | null;
}

export interface TransferResult {
  id: string;
  from_account_id: string;
  to_account_id: string;
  date: string;
  amount_minor: number;
  to_amount_minor: number;
  from_currency: string;
  to_currency: string;
  rate_micros: number;
  source_transaction_id: string;
  target_transaction_id: string;
}

export type PlannedEventDirection = "income" | "expense";
export type PlannedEventStatus = "planned" | "pending" | "settled" | "cancelled";
export type Recurrence = "none" | "weekly" | "monthly" | "quarterly" | "yearly";

export interface PlannedEvent {
  id: string;
  name: string;
  date: string;
  direction: PlannedEventDirection;
  amount_minor: number;
  currency: string;
  scenario: string;
  status: PlannedEventStatus;
  include_in_projection: boolean;
  recurrence: Recurrence;
  account_id: string | null;
  category_id: string | null;
  counterparty: string | null;
  notes: string | null;
  created_at: string;
  updated_at: string;
}

export interface PlannedEventInput {
  name: string;
  date: string;
  direction: PlannedEventDirection;
  amount_minor: number;
  currency: string;
  scenario?: string;
  status?: PlannedEventStatus;
  include_in_projection?: boolean;
  recurrence?: Recurrence;
  account_id?: string | null;
  category_id?: string | null;
  counterparty?: string | null;
  notes?: string | null;
}

export interface ProjectionCurrency {
  currency: string;
  starting_minor: number;
  planned_income_minor: number;
  planned_expenses_minor: number;
  projected_minor: number;
  events: Array<{ id: string; name: string; date: string; direction: string; amount_minor: number }>;
}

export interface Projection {
  to: string;
  scenario: string;
  currencies: ProjectionCurrency[];
}

export interface PlanVsRealRow {
  month: string;
  actual_income_minor: number;
  actual_expenses_minor: number;
  actual_net_minor: number;
  planned_income_minor: number;
  planned_expenses_minor: number;
  planned_net_minor: number;
  difference_minor: number;
}

export interface PlanVsReal {
  currency: string;
  rows: PlanVsRealRow[];
}

export interface PlanningSettings {
  needs_pct: number;
  wants_pct: number;
  savings_pct: number;
  expected_monthly_income_minor: number | null;
}

export interface AllocationBucket {
  bucket: string;
  pct: number;
  target_minor: number;
  spent_minor: number;
  remaining_minor: number;
}

export interface Allocation {
  month: string;
  currency: string;
  income_minor: number;
  needs: AllocationBucket;
  wants: AllocationBucket;
  savings: AllocationBucket;
  goals_required_monthly_minor: number;
  pocket_minor: number;
  uncategorized_spent_minor: number;
}

export interface Runway {
  currency: string;
  total_assets_minor: number;
  monthly_essential_minor: number;
  months_covered: number | null;
  target_3_months_minor: number;
  target_6_months_minor: number;
}

export interface GoalMilestone {
  id: string;
  goal_id: string;
  name: string;
  target_minor: number;
  target_date: string | null;
  reached: boolean;
  created_at: string;
  updated_at: string;
}

export interface Reminder {
  id: string;
  title: string;
  due_date: string;
  cadence: "none" | "weekly" | "monthly" | "quarterly" | "yearly";
  notes: string | null;
  completed_at: string | null;
  created_at: string;
  updated_at: string;
}

export interface Investment {
  id: string;
  name: string;
  symbol: string | null;
  asset_class: "fund" | "etf" | "stock" | "crypto" | "cash" | "other";
  invested_minor: number;
  current_value_minor: number;
  gain_minor: number;
  currency: string;
  notes: string | null;
  created_at: string;
  updated_at: string;
}

export interface InvestmentList {
  items: Investment[];
  totals: Array<{ currency: string; invested_minor: number; current_value_minor: number; gain_minor: number }>;
}

export interface FrameworkDraft {
  accounts: Array<{ name: string; currency: string; balance_minor: number; type: string }>;
  income: Array<{ name: string; amount_minor: number; currency: string; note?: string | null }>;
  expenses: Array<{ name: string; amount_minor: number; currency: string; note?: string | null }>;
  categories: Array<{ name: string; bucket: string | null }>;
  goal: { name: string; target_minor: number; currency: string; target_date: string | null } | null;
  milestones: Array<{ name: string; target_minor: number; target_date: string | null }>;
  planned_events: Array<{ name: string; date: string; direction: string; amount_minor: number; currency: string; scenario: string; include_in_projection: boolean; recurrence: string }>;
  investments: Array<{ name: string; asset_class: string; invested_minor: number; current_value_minor: number; currency: string; symbol: string | null }>;
  reminders: Array<{ title: string; due_date: string; cadence: string }>;
  conversion: { from_currency: string; to_currency: string; rate_micros: number; date: string | null } | null;
  pocket_scenarios: Array<{ goal_minor: number; currency: string; pocket_minor: number }>;
  rules: string[];
  checklist: string[];
}

export interface FrameworkDocument {
  id: string;
  filename: string;
  status: "parsed" | "applied";
  draft: FrameworkDraft;
  warnings: string[];
  provider: string | null;
  model: string | null;
  created_at: string;
  updated_at: string;
  applied_at: string | null;
}

export interface FrameworkApplyResult {
  document_id: string;
  status: string;
  created_accounts: number;
  created_categories: number;
  created_goal_id: string | null;
  created_milestones: number;
  created_planned_events: number;
  created_investments: number;
  created_reminders: number;
  created_fx_rate_id: string | null;
}
