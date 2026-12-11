/** Shapes mirroring apps/fin-api/src/fin_api/schemas.py. */

export type AccountType = "checking" | "savings" | "cash" | "credit_card" | "loan" | "other";
export type CategoryKind = "income" | "expense" | "transfer";

export interface User {
  id: string;
  email: string;
  base_currency: string;
  created_at: string;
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

export interface RegisterResult {
  user: User;
  authenticated: boolean;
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

export interface AccountCreateInput {
  name: string;
  type: AccountType;
  currency: string;
  institution?: string | null;
  opening_balance_minor?: number;
}

export interface Category {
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

export interface ApiErrorEnvelope {
  error: {
    code: string;
    message: string;
    details: Record<string, unknown>;
    request_id: string | null;
  };
}
