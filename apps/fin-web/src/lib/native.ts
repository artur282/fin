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

/** The active mirror rows of one entity (account, transaction, ...). */
export async function nativeList(entity: string): Promise<unknown[]> {
  return (await requireBridge()("local_list", { entity })) as unknown[];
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
