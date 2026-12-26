/**
 * Typed bridge to the Fin desktop shell.
 *
 * The desktop build enables app.withGlobalTauri, so the same-origin web bundle
 * calls the Rust local_* commands through window.__TAURI__ with no extra
 * package. In a plain browser the global is absent: nativeAvailable() answers
 * false and every wrapper rejects with the same message, so callers
 * feature-detect before touching the bridge.
 *
 * Argument names mirror Tauri's camelCase binding of the Rust command
 * parameters (baseUrl, accessToken, entityId, mutationId). The read DTOs
 * serialize with snake_case Rust field names; each wrapper maps them to a
 * camelCase TypeScript type here so no component sees the wire shape.
 */

import { MAX_FILE_BYTES } from "./constants";
import { downloadJsonFile } from "./download";
import type { LocalBackupFile, TokenPair, User } from "./types";

/** The invoke function Tauri installs on the page. */
export type TauriInvoke = (
  command: string,
  args?: Record<string, unknown>,
) => Promise<unknown>;

/** The global API Tauri adds when app.withGlobalTauri is enabled. */
export interface TauriGlobal {
  core?: { invoke?: TauriInvoke };
  /** Older or partial shells attach invoke directly. */
  invoke?: TauriInvoke;
}

declare global {
  interface Window {
    __TAURI__?: TauriGlobal;
  }
}

export const NATIVE_UNAVAILABLE_MESSAGE =
  "The desktop bridge is not available in this browser.";

/** The outbox and conflict counters plus the sync cursor. */
export interface NativeStatus {
  pending: number;
  conflicts: number;
  lastSeq: number;
  bootstrapDone: boolean;
}

/** One rejected local mutation waiting for a decision. */
export interface NativeConflict {
  mutationId: string;
  entity: string;
  entityId: string;
  op: string;
  baseVersion: number;
  serverVersion: number | null;
  serverPayload: unknown;
  reason: string;
  createdAt: string;
}

/** The row id, the queued mutation and the optimistic version after a write. */
export interface NativeWriteResult {
  entityId: string;
  mutationId: string;
  version: number;
}

/** What one local_sync pass did. */
export interface NativeSyncReport {
  bootstrapped: boolean;
  pushed: number;
  pulled: number;
  conflicts: number;
}

interface RawStatus {
  pending: number;
  conflicts: number;
  last_seq: number;
  bootstrap_done: boolean;
}

interface RawConflict {
  mutation_id: string;
  entity: string;
  entity_id: string;
  op: string;
  base_version: number;
  server_version: number | null;
  server_payload: unknown;
  reason: string;
  created_at: string;
}

interface RawSyncReport {
  bootstrapped: boolean;
  pushed: number;
  pulled: number;
  conflicts: number;
}

function bridgeInvoke(): TauriInvoke | null {
  if (typeof window === "undefined") {
    return null;
  }
  const tauri = window.__TAURI__;
  if (!tauri) {
    return null;
  }
  const owner = tauri.core ?? tauri;
  const candidate = owner.invoke;
  if (typeof candidate !== "function") {
    return null;
  }
  return candidate.bind(owner);
}

/** True when this page runs inside the desktop shell. */
export function nativeAvailable(): boolean {
  return bridgeInvoke() !== null;
}

function requireBridge(): TauriInvoke {
  const invoke = bridgeInvoke();
  if (!invoke) {
    throw new Error(NATIVE_UNAVAILABLE_MESSAGE);
  }
  return invoke;
}

/** Counters for the sync bar. */
export async function nativeStatus(): Promise<NativeStatus> {
  const raw = (await requireBridge()("local_status")) as RawStatus;
  return {
    pending: raw.pending,
    conflicts: raw.conflicts,
    lastSeq: raw.last_seq,
    bootstrapDone: raw.bootstrap_done,
  };
}

/**
 * One page of the active mirror rows of one entity (account, transaction, ...).
 *
 * `limit` is a page size the Rust store bounds (1..=500) and `offset` walks
 * the pages in `(created_at, id)` order, so a caller can read a mirror larger
 * than one page without the list silently stopping at the first 500 rows.
 */
export async function nativeList(
  entity: string,
  limit: number,
  offset = 0,
): Promise<unknown[]> {
  return (await requireBridge()("local_list", {
    entity,
    limit,
    offset,
  })) as unknown[];
}

/**
 * One mirror row by entity and id, or null when the mirror never stored it.
 * Tombstones are returned as stored, so a caller that needs a live row checks
 * `deleted_at` itself.
 */
export async function nativeGet(
  entity: string,
  entityId: string,
): Promise<unknown | null> {
  return (await requireBridge()("local_get", { entity, entityId })) as
    | unknown
    | null;
}

/** Optimistically writes a new row and queues its create. */
export async function nativeCreate(
  entity: string,
  payload: unknown,
): Promise<NativeWriteResult> {
  return (await requireBridge()("local_create", {
    entity,
    payload,
  })) as NativeWriteResult;
}

/** Applies one optimistic edit and queues it. */
export async function nativeUpdate(
  entity: string,
  entityId: string,
  payload: unknown,
): Promise<NativeWriteResult> {
  return (await requireBridge()("local_update", {
    entity,
    entityId,
    payload,
  })) as NativeWriteResult;
}

/** Writes a local tombstone and queues the delete. */
export async function nativeDelete(
  entity: string,
  entityId: string,
): Promise<NativeWriteResult> {
  return (await requireBridge()("local_delete", {
    entity,
    entityId,
  })) as NativeWriteResult;
}

/** The unresolved conflicts, oldest first. */
export async function nativeConflicts(): Promise<NativeConflict[]> {
  const rows = (await requireBridge()("local_conflicts")) as RawConflict[];
  return rows.map((raw) => ({
    mutationId: raw.mutation_id,
    entity: raw.entity,
    entityId: raw.entity_id,
    op: raw.op,
    baseVersion: raw.base_version,
    serverVersion: raw.server_version,
    serverPayload: raw.server_payload,
    reason: raw.reason,
    createdAt: raw.created_at,
  }));
}

/** Drops one conflict; the server row already holds the winning value. */
export async function nativeResolveConflict(mutationId: string): Promise<void> {
  await requireBridge()("local_resolve_conflict", { mutationId });
}

/** Runs one sync pass against the API with the in-memory access token. */
export async function nativeSync(
  baseUrl: string,
  accessToken: string,
): Promise<NativeSyncReport> {
  const raw = (await requireBridge()("local_sync", {
    baseUrl,
    accessToken,
  })) as RawSyncReport;
  return {
    bootstrapped: raw.bootstrapped,
    pushed: raw.pushed,
    pulled: raw.pulled,
    conflicts: raw.conflicts,
  };
}

/**
 * A command rejection is the Rust CommandError Display string, so a string
 * failure is already user-facing; anything else falls back to a generic line.
 */
export function nativeErrorMessage(error: unknown): string {
  if (typeof error === "string" && error.trim() !== "") {
    return error;
  }
  if (error instanceof Error && error.message.trim() !== "") {
    return error.message;
  }
  return "The desktop command failed. Try again.";
}

// --- device profile, local mode and the server connection -----------------

/** How the device profile is backed. */
export type NativeProfileMode = "local" | "server";

/** The device profile the native store reports. */
export interface NativeProfile {
  mode: NativeProfileMode;
  profileId: string;
  baseCurrency: string;
  createdAt: string;
}

/** The `local_login` response: the user, the token pair and keyring status. */
export interface NativeLogin {
  user: User;
  tokens: TokenPair;
  /** True when the refresh token, URL and email were saved in the OS keyring. */
  credentialsPersisted: boolean;
  /** Memory-only session notice when the OS keyring was unavailable. */
  credentialsNotice: string | null;
}

interface RawLogin {
  user: User;
  tokens: TokenPair;
  credentials_persisted?: boolean;
  credentials_notice?: string | null;
}

/** A server session restored from the OS keyring after a restart. */
export interface NativeRestoredSession {
  user: User;
  accessToken: string;
  baseUrl: string;
  credentialsPersisted: boolean;
  credentialsNotice: string | null;
}

interface RawRestoredSession {
  user: User;
  access_token: string;
  base_url: string;
  credentials_persisted: boolean;
  credentials_notice: string | null;
}

/** A refreshed access token after the keyring rotated the refresh token. */
export interface NativeRefreshedSession {
  accessToken: string;
  baseUrl: string;
  credentialsPersisted: boolean;
  credentialsNotice: string | null;
}

interface RawRefreshedSession {
  access_token: string;
  base_url: string;
  credentials_persisted: boolean;
  credentials_notice: string | null;
}

interface RawProfile {
  mode: NativeProfileMode;
  profile_id: string;
  base_currency: string;
  created_at: string;
}

function toProfile(raw: RawProfile): NativeProfile {
  return {
    mode: raw.mode,
    profileId: raw.profile_id,
    baseCurrency: raw.base_currency,
    createdAt: raw.created_at,
  };
}

/** The device profile, or null on a first run (no welcome choice yet). */
export async function nativeProfile(): Promise<NativeProfile | null> {
  const raw = (await requireBridge()("local_profile")) as RawProfile | null;
  return raw === null ? null : toProfile(raw);
}

/** Creates the local profile and seeds the starter ledger once. */
export async function nativeInit(): Promise<NativeProfile> {
  return toProfile((await requireBridge()("local_init")) as RawProfile);
}

/** Stores a new base currency on the device profile. */
export async function nativeSetBaseCurrency(currency: string): Promise<NativeProfile> {
  const raw = (await requireBridge()("local_set_base_currency", {
    currency,
  })) as RawProfile;
  return toProfile(raw);
}

/**
 * Logs in to a server once. The Rust command stores the refresh token, server
 * URL and email in the OS keyring; the access token stays in memory only.
 * When the keyring is unavailable the login still succeeds with a notice and
 * no plaintext fallback.
 */
export async function nativeLogin(
  baseUrl: string,
  email: string,
  password: string,
): Promise<NativeLogin> {
  const raw = (await requireBridge()("local_login", {
    baseUrl,
    email,
    password,
  })) as RawLogin;
  return {
    user: raw.user,
    tokens: raw.tokens,
    credentialsPersisted: raw.credentials_persisted ?? false,
    credentialsNotice: raw.credentials_notice ?? null,
  };
}

/**
 * Restores the native server session from the OS keyring after a restart.
 *
 * Returns null when no credentials exist or the server revoked the refresh
 * token (the Rust command clears the keyring on 401).
 */
export async function nativeRestoreSession(): Promise<NativeRestoredSession | null> {
  const raw = (await requireBridge()("local_restore_session")) as
    | RawRestoredSession
    | null;
  if (raw === null) {
    return null;
  }
  return {
    user: raw.user,
    accessToken: raw.access_token,
    baseUrl: raw.base_url,
    credentialsPersisted: raw.credentials_persisted,
    credentialsNotice: raw.credentials_notice,
  };
}

/**
 * Refreshes the native server session. The keyring overwrites the refresh
 * token with the rotated one before this returns the new access token.
 */
export async function nativeRefreshSession(): Promise<NativeRefreshedSession | null> {
  const raw = (await requireBridge()("local_refresh_session")) as
    | RawRefreshedSession
    | null;
  if (raw === null) {
    return null;
  }
  return {
    accessToken: raw.access_token,
    baseUrl: raw.base_url,
    credentialsPersisted: raw.credentials_persisted,
    credentialsNotice: raw.credentials_notice,
  };
}

/** Clears the keyring-held server session on sign-out. */
export async function nativeClearCredentials(): Promise<void> {
  await requireBridge()("local_clear_credentials");
}

/** True when the server account holds no financial data at all. */
export async function nativeServerEmpty(
  baseUrl: string,
  accessToken: string,
): Promise<boolean> {
  return (await requireBridge()("local_server_empty", {
    baseUrl,
    accessToken,
  })) as boolean;
}

/** Pushes the outbox, then bootstraps and pulls through the native engine. */
export async function nativeUpload(
  baseUrl: string,
  accessToken: string,
): Promise<NativeSyncReport> {
  const raw = (await requireBridge()("local_upload", {
    baseUrl,
    accessToken,
  })) as RawSyncReport;
  return {
    bootstrapped: raw.bootstrapped,
    pushed: raw.pushed,
    pulled: raw.pulled,
    conflicts: raw.conflicts,
  };
}

/** Replaces the local ledger with the server snapshot and flips the profile. */
export async function nativeUseServer(
  baseUrl: string,
  accessToken: string,
): Promise<NativeProfile> {
  const raw = (await requireBridge()("local_use_server", {
    baseUrl,
    accessToken,
  })) as RawProfile;
  return toProfile(raw);
}
// --- local backup and restore ---------------------------------------------

/**
 * The largest backup file the restore flow reads, in bytes.
 *
 * The native store enforces the same cap; checking here first means a huge
 * file is never read into the page at all.
 */
export const MAX_BACKUP_BYTES = MAX_FILE_BYTES;

/** How many rows of each entity a backup document holds. */
export interface NativeBackupCounts {
  accounts: number;
  categories: number;
  transactions: number;
  subscriptions: number;
  budgets: number;
  goals: number;
}

/** A validated backup document as the restore preview reads it. */
export interface NativeBackupPreview {
  exportedAt: string;
  appVersion: string;
  /** The base currency the device adopts when it restores the document. */
  baseCurrency: string;
  counts: NativeBackupCounts;
  /** True when the file is a v2 encrypted envelope. */
  encrypted: boolean;
}

/** The exported document and the dated file name it must be saved under. */
export interface NativeBackupExport {
  fileName: string;
  document: LocalBackupFile;
}

/** What a restore wrote and the profile it left behind. */
export interface NativeRestoreReport {
  profile: NativeProfile;
  counts: NativeBackupCounts;
}

interface RawBackupExport {
  file_name: string;
  document: LocalBackupFile;
}

interface RawBackupPreview {
  exported_at: string;
  app_version: string;
  base_currency: string;
  counts: NativeBackupCounts;
  encrypted?: boolean;
}

interface RawRestoreReport {
  profile: RawProfile;
  counts: NativeBackupCounts;
}

/**
 * Exports the local ledger as a `fin-local-backup` document.
 *
 * An empty passphrase writes the plaintext v1 file; a passphrase encrypts the
 * document as the portable v2 AES-256-GCM envelope shared with Android.
 * Only a local profile has one: the command refuses a server profile with the
 * typed message pointing at the server export.
 */
export async function nativeExportBackup(passphrase = ""): Promise<NativeBackupExport> {
  const raw = (passphrase === ""
    ? await requireBridge()("local_export_backup")
    : await requireBridge()("local_export_backup", { passphrase })) as RawBackupExport;
  return { fileName: raw.file_name, document: raw.document };
}

/**
 * Validates a backup document and reports what a restore would write.
 *
 * A v2 encrypted document needs its passphrase; an unused passphrase is
 * ignored for a plaintext v1 file. Nothing is written.
 */
export async function nativePreviewBackup(
  contents: string,
  passphrase = "",
): Promise<NativeBackupPreview> {
  const args: Record<string, unknown> = { contents };
  if (passphrase !== "") {
    args.passphrase = passphrase;
  }
  const raw = (await requireBridge()("local_backup_preview", args)) as RawBackupPreview;
  return {
    exportedAt: raw.exported_at,
    appVersion: raw.app_version,
    baseCurrency: raw.base_currency,
    counts: raw.counts,
    encrypted: raw.encrypted ?? false,
  };
}

/** Replaces the local ledger with a validated plaintext or encrypted backup. */
export async function nativeRestoreBackup(
  contents: string,
  passphrase = "",
): Promise<NativeRestoreReport> {
  const args: Record<string, unknown> = { contents };
  if (passphrase !== "") {
    args.passphrase = passphrase;
  }
  const raw = (await requireBridge()("local_restore_backup", args)) as RawRestoreReport;
  return { profile: toProfile(raw.profile), counts: raw.counts };
}

/** Hands an exported backup to the browser as a JSON file. */
export function downloadBackup(exported: NativeBackupExport): void {
  downloadJsonFile(exported.fileName, exported.document);
}

export async function nativeUpdateReadyVersion(): Promise<string | null> {
  const value = await requireBridge()("update_ready_version");
  return typeof value === "string" && value.length > 0 ? value : null;
}

// --- local AI provider bridge ---------------------------------------------

/** One image attached to a local AI chat message. */
export interface NativeAiImage {
  media_type: string;
  data_base64: string;
}

/** One chat message sent to the native provider transport. */
export interface NativeAiMessage {
  role: "system" | "user" | "assistant";
  content: string;
  images?: NativeAiImage[];
}

/** The request shape the Rust bridge expects (snake_case fields). */
export interface NativeAiChatRequest {
  provider_id: string;
  provider: string;
  model: string;
  base_url?: string | null;
  messages: NativeAiMessage[];
  max_tokens?: number;
  temperature?: number;
  response_schema?: unknown;
}

/** Token usage reported by the provider. */
export interface NativeAiUsage {
  input_tokens: number;
  output_tokens: number;
  total_tokens: number;
}

/** The provider answer returned by the native bridge. */
export interface NativeAiChatResponse {
  provider: string;
  model: string;
  text: string;
  usage: NativeAiUsage;
  finish_reason: string | null;
}

/** Stores one provider API key in the OS keyring; the key never returns. */
export async function nativeAiSaveSecret(
  providerId: string,
  apiKey: string,
): Promise<void> {
  await requireBridge()("local_ai_save_secret", { providerId, apiKey });
}

/** Removes one provider API key from the OS keyring. */
export async function nativeAiDeleteSecret(providerId: string): Promise<void> {
  await requireBridge()("local_ai_delete_secret", { providerId });
}

/** Runs one provider chat request through the native HTTP bridge. */
export async function nativeAiChat(
  request: NativeAiChatRequest,
): Promise<NativeAiChatResponse> {
  const raw = (await requireBridge()("local_ai_chat", { request })) as {
    provider: string;
    model: string;
    text: string;
    usage?: Partial<NativeAiUsage>;
    finish_reason?: string | null;
  };
  return {
    provider: raw.provider,
    model: raw.model,
    text: raw.text,
    usage: {
      input_tokens: raw.usage?.input_tokens ?? 0,
      output_tokens: raw.usage?.output_tokens ?? 0,
      total_tokens: raw.usage?.total_tokens ?? 0,
    },
    finish_reason: raw.finish_reason ?? null,
  };
}

/** Runs the minimal chat that proves provider reachability and key validity. */
export async function nativeAiProbe(
  providerId: string,
  provider: string,
  model: string,
  baseUrl: string | null,
): Promise<string> {
  return (await requireBridge()("local_ai_probe", {
    providerId,
    provider,
    model,
    baseUrl,
  })) as string;
}
