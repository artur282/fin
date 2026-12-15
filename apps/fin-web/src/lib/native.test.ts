import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import {
  MAX_BACKUP_BYTES,
  NATIVE_UNAVAILABLE_MESSAGE,
  downloadBackup,
  nativeAvailable,
  nativeClearCredentials,
  nativeConflicts,
  nativeCreate,
  nativeDelete,
  nativeErrorMessage,
  nativeExportBackup,
  nativeInit,
  nativeList,
  nativeLogin,
  nativePreviewBackup,
  nativeProfile,
  nativeRefreshSession,
  nativeResolveConflict,
  nativeRestoreBackup,
  nativeRestoreSession,
  nativeServerEmpty,
  nativeSetBaseCurrency,
  nativeStatus,
  nativeSync,
  nativeUpdate,
  nativeUpload,
  nativeUseServer,
  type TauriGlobal,
} from "./native";
import { MAX_FILE_BYTES } from "./constants";
import { DOWNLOAD_REVOKE_DELAY_MS } from "./download";
import type { LocalBackupDocument } from "./types";

const backupDocument: LocalBackupDocument = {
  app: "fin",
  kind: "fin-local-backup",
  schema_version: 1,
  exported_at: "2026-12-14T10:00:00.000Z",
  app_version: "0.1.3",
  profile: {
    profile_id: "0194f0a0-0000-7000-8000-0000000000cc",
    base_currency: "EUR",
  },
  accounts: [],
  categories: [],
  transactions: [],
  subscriptions: [],
  budgets: [],
  goals: [],
};

const rawStatus = {
  pending: 2,
  conflicts: 1,
  last_seq: 41,
  bootstrap_done: true,
};

const rawConflict = {
  mutation_id: "0194f0a0-0000-7000-8000-0000000000aa",
  entity: "transaction",
  entity_id: "0194f0a0-0000-7000-8000-0000000000bb",
  op: "update",
  base_version: 2,
  server_version: 3,
  server_payload: { amount_minor: 1299, version: 3 },
  reason: "version_mismatch",
  created_at: "2026-12-01T10:30:00Z",
};

type InvokeMock = ReturnType<
  typeof vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>
>;

function installBridge(shape: "core" | "legacy"): InvokeMock {
  const invoke = vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>();
  const tauri: TauriGlobal = shape === "core" ? { core: { invoke } } : { invoke };
  window.__TAURI__ = tauri;
  return invoke;
}

describe("native bridge", () => {
  beforeEach(() => {
    delete window.__TAURI__;
  });

  afterEach(() => {
    delete window.__TAURI__;
  });

  it("reports no bridge in a plain browser, and finds both Tauri global shapes", () => {
    expect(nativeAvailable()).toBe(false);

    installBridge("core");
    expect(nativeAvailable()).toBe(true);

    delete window.__TAURI__;
    installBridge("legacy");
    expect(nativeAvailable()).toBe(true);
  });

  it("reads the local status and maps the snake_case DTO to camelCase", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue(rawStatus);

    await expect(nativeStatus()).resolves.toEqual({
      pending: 2,
      conflicts: 1,
      lastSeq: 41,
      bootstrapDone: true,
    });
    expect(invoke).toHaveBeenCalledWith("local_status");
  });

  it("lists one page of an entity's rows with the entity, limit and offset", async () => {
    const invoke = installBridge("core");
    const rows = [{ id: "a-1", name: "Everyday" }];
    invoke.mockResolvedValue(rows);

    await expect(nativeList("account", 500)).resolves.toEqual(rows);
    expect(invoke).toHaveBeenCalledWith("local_list", {
      entity: "account",
      limit: 500,
      offset: 0,
    });

    invoke.mockResolvedValue([]);
    await expect(nativeList("transaction", 500, 1_000)).resolves.toEqual([]);
    expect(invoke).toHaveBeenLastCalledWith("local_list", {
      entity: "transaction",
      limit: 500,
      offset: 1_000,
    });
  });

  it("creates, updates and deletes through the write commands with camelCase arguments", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue({ entityId: "e-1", mutationId: "m-1", version: 1 });

    await expect(nativeCreate("account", { name: "Everyday" })).resolves.toEqual({
      entityId: "e-1",
      mutationId: "m-1",
      version: 1,
    });
    expect(invoke).toHaveBeenLastCalledWith("local_create", {
      entity: "account",
      payload: { name: "Everyday" },
    });

    invoke.mockResolvedValue({ entityId: "e-1", mutationId: "m-1", version: 2 });
    await expect(nativeUpdate("account", "e-1", { name: "Cash" })).resolves.toEqual({
      entityId: "e-1",
      mutationId: "m-1",
      version: 2,
    });
    expect(invoke).toHaveBeenLastCalledWith("local_update", {
      entity: "account",
      entityId: "e-1",
      payload: { name: "Cash" },
    });

    await expect(nativeDelete("account", "e-1")).resolves.toEqual({
      entityId: "e-1",
      mutationId: "m-1",
      version: 2,
    });
    expect(invoke).toHaveBeenLastCalledWith("local_delete", {
      entity: "account",
      entityId: "e-1",
    });
  });

  it("maps conflict rows to camelCase keys", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue([rawConflict]);

    await expect(nativeConflicts()).resolves.toEqual([
      {
        mutationId: "0194f0a0-0000-7000-8000-0000000000aa",
        entity: "transaction",
        entityId: "0194f0a0-0000-7000-8000-0000000000bb",
        op: "update",
        baseVersion: 2,
        serverVersion: 3,
        serverPayload: { amount_minor: 1299, version: 3 },
        reason: "version_mismatch",
        createdAt: "2026-12-01T10:30:00Z",
      },
    ]);
    expect(invoke).toHaveBeenCalledWith("local_conflicts");
  });

  it("keeps a null server version from the conflict DTO", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue([{ ...rawConflict, server_version: null, server_payload: null }]);

    const [conflict] = await nativeConflicts();
    expect(conflict?.serverVersion).toBeNull();
    expect(conflict?.serverPayload).toBeNull();
  });

  it("resolves one conflict by mutation id", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue(undefined);

    await expect(nativeResolveConflict("m-1")).resolves.toBeUndefined();
    expect(invoke).toHaveBeenCalledWith("local_resolve_conflict", { mutationId: "m-1" });
  });

  it("runs a sync with the base URL and the access token", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue({ bootstrapped: false, pushed: 2, pulled: 5, conflicts: 1 });

    await expect(nativeSync("http://127.0.0.1:8000", "token-1")).resolves.toEqual({
      bootstrapped: false,
      pushed: 2,
      pulled: 5,
      conflicts: 1,
    });
    expect(invoke).toHaveBeenCalledWith("local_sync", {
      baseUrl: "http://127.0.0.1:8000",
      accessToken: "token-1",
    });
  });

  it("rejects every wrapper with the same message when no bridge exists", async () => {
    await expect(nativeStatus()).rejects.toThrow(NATIVE_UNAVAILABLE_MESSAGE);
    await expect(nativeList("account", 500)).rejects.toThrow(NATIVE_UNAVAILABLE_MESSAGE);
    await expect(nativeConflicts()).rejects.toThrow(NATIVE_UNAVAILABLE_MESSAGE);
    await expect(nativeSync("http://127.0.0.1:8000", "token-1")).rejects.toThrow(
      NATIVE_UNAVAILABLE_MESSAGE,
    );
  });

  it("turns a rejected command string into a readable message", () => {
    expect(nativeErrorMessage("sync failed: connection refused")).toBe(
      "sync failed: connection refused",
    );
    expect(nativeErrorMessage(new Error("the local store is unavailable"))).toBe(
      "the local store is unavailable",
    );
    expect(nativeErrorMessage({ unexpected: true })).toBe(
      "The desktop command failed. Try again.",
    );
    expect(nativeErrorMessage("")).toBe("The desktop command failed. Try again.");
  });

  it("reads the device profile and maps it to camelCase", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue({
      mode: "local",
      profile_id: "0194f0a0-0000-7000-8000-0000000000cc",
      base_currency: "EUR",
      created_at: "2026-12-14T09:00:00.000Z",
    });

    await expect(nativeProfile()).resolves.toEqual({
      mode: "local",
      profileId: "0194f0a0-0000-7000-8000-0000000000cc",
      baseCurrency: "EUR",
      createdAt: "2026-12-14T09:00:00.000Z",
    });
    expect(invoke).toHaveBeenCalledWith("local_profile");

    invoke.mockResolvedValue(null);
    await expect(nativeProfile()).resolves.toBeNull();
  });

  it("initializes the local profile and stores the base currency", async () => {
    const invoke = installBridge("core");
    const profile = {
      mode: "local",
      profile_id: "p-1",
      base_currency: "EUR",
      created_at: "2026-12-14T09:00:00.000Z",
    };
    invoke.mockResolvedValue(profile);

    await expect(nativeInit()).resolves.toEqual({
      mode: "local",
      profileId: "p-1",
      baseCurrency: "EUR",
      createdAt: "2026-12-14T09:00:00.000Z",
    });
    expect(invoke).toHaveBeenLastCalledWith("local_init");

    invoke.mockResolvedValue({ ...profile, base_currency: "USD" });
    await expect(nativeSetBaseCurrency("USD")).resolves.toMatchObject({
      baseCurrency: "USD",
    });
    expect(invoke).toHaveBeenLastCalledWith("local_set_base_currency", {
      currency: "USD",
    });
  });

  it("logs in with the credentials and never keeps them", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue({
      user: {
        id: "user-1",
        email: "demo@example.com",
        base_currency: "EUR",
        created_at: "2026-01-01T00:00:00Z",
      },
      tokens: {
        access_token: "token-1",
        refresh_token: "refresh-1",
        token_type: "bearer",
        expires_in: 900,
      },
      credentials_persisted: true,
      credentials_notice: null,
    });

    const login = await nativeLogin("https://fin.example.test", "demo@example.com", "secret");
    expect(login.user.email).toBe("demo@example.com");
    expect(login.tokens.access_token).toBe("token-1");
    expect(login.credentialsPersisted).toBe(true);
    expect(login.credentialsNotice).toBeNull();
    expect(invoke).toHaveBeenCalledWith("local_login", {
      baseUrl: "https://fin.example.test",
      email: "demo@example.com",
      password: "secret",
    });
  });

  it("maps a memory-only login notice when the keyring is unavailable", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue({
      user: {
        id: "user-1",
        email: "demo@example.com",
        base_currency: "EUR",
        created_at: "2026-01-01T00:00:00Z",
      },
      tokens: {
        access_token: "token-1",
        refresh_token: "refresh-1",
        token_type: "bearer",
        expires_in: 900,
      },
      credentials_persisted: false,
      credentials_notice: "Server credentials could not be saved in the OS keyring",
    });

    const login = await nativeLogin("https://fin.example.test", "demo@example.com", "secret");
    expect(login.credentialsPersisted).toBe(false);
    expect(login.credentialsNotice).toContain("keyring");
  });

  it("restores and refreshes the desktop session through the keyring commands", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue({
      user: {
        id: "user-1",
        email: "demo@example.com",
        base_currency: "EUR",
        created_at: "2026-01-01T00:00:00Z",
      },
      access_token: "token-restored",
      base_url: "https://fin.example.test",
      credentials_persisted: true,
      credentials_notice: null,
    });
    await expect(nativeRestoreSession()).resolves.toEqual({
      user: {
        id: "user-1",
        email: "demo@example.com",
        base_currency: "EUR",
        created_at: "2026-01-01T00:00:00Z",
      },
      accessToken: "token-restored",
      baseUrl: "https://fin.example.test",
      credentialsPersisted: true,
      credentialsNotice: null,
    });
    expect(invoke).toHaveBeenCalledWith("local_restore_session");

    invoke.mockResolvedValue(null);
    await expect(nativeRestoreSession()).resolves.toBeNull();

    invoke.mockResolvedValue({
      access_token: "token-refreshed",
      base_url: "https://fin.example.test",
      credentials_persisted: true,
      credentials_notice: null,
    });
    await expect(nativeRefreshSession()).resolves.toEqual({
      accessToken: "token-refreshed",
      baseUrl: "https://fin.example.test",
      credentialsPersisted: true,
      credentialsNotice: null,
    });
    expect(invoke).toHaveBeenLastCalledWith("local_refresh_session");

    invoke.mockResolvedValue(undefined);
    await expect(nativeClearCredentials()).resolves.toBeUndefined();
    expect(invoke).toHaveBeenLastCalledWith("local_clear_credentials");
  });

  it("checks the server, uploads and adopts the server snapshot", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue(true);
    await expect(nativeServerEmpty("https://fin.example.test", "token-1")).resolves.toBe(true);
    expect(invoke).toHaveBeenLastCalledWith("local_server_empty", {
      baseUrl: "https://fin.example.test",
      accessToken: "token-1",
    });

    invoke.mockResolvedValue({ bootstrapped: true, pushed: 3, pulled: 0, conflicts: 0 });
    await expect(nativeUpload("https://fin.example.test", "token-1")).resolves.toEqual({
      bootstrapped: true,
      pushed: 3,
      pulled: 0,
      conflicts: 0,
    });
    expect(invoke).toHaveBeenLastCalledWith("local_upload", {
      baseUrl: "https://fin.example.test",
      accessToken: "token-1",
    });

    invoke.mockResolvedValue({
      mode: "server",
      profile_id: "p-1",
      base_currency: "EUR",
      created_at: "2026-12-14T09:00:00.000Z",
    });
    await expect(nativeUseServer("https://fin.example.test", "token-1")).resolves.toMatchObject({
      mode: "server",
    });
    expect(invoke).toHaveBeenLastCalledWith("local_use_server", {
      baseUrl: "https://fin.example.test",
      accessToken: "token-1",
    });
  });

  it("rejects the profile wrappers without a bridge too", async () => {
    await expect(nativeProfile()).rejects.toThrow(NATIVE_UNAVAILABLE_MESSAGE);
    await expect(nativeInit()).rejects.toThrow(NATIVE_UNAVAILABLE_MESSAGE);
    await expect(
      nativeLogin("https://fin.example.test", "demo@example.com", "secret"),
    ).rejects.toThrow(NATIVE_UNAVAILABLE_MESSAGE);
  });

  it("exports, previews and restores a local backup through the bridge", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue({
      file_name: "fin-backup-2026-12-14.json",
      document: backupDocument,
    });

    await expect(nativeExportBackup()).resolves.toEqual({
      fileName: "fin-backup-2026-12-14.json",
      document: backupDocument,
    });
    expect(invoke).toHaveBeenLastCalledWith("local_export_backup");

    const counts = {
      accounts: 2,
      categories: 3,
      transactions: 4,
      subscriptions: 5,
      budgets: 6,
      goals: 7,
    };
    invoke.mockResolvedValue({
      exported_at: "2026-12-14T10:00:00.000Z",
      app_version: "0.1.3",
      base_currency: "USD",
      counts,
      encrypted: false,
    });
    await expect(nativePreviewBackup("{backup}")).resolves.toEqual({
      exportedAt: "2026-12-14T10:00:00.000Z",
      appVersion: "0.1.3",
      baseCurrency: "USD",
      counts,
      encrypted: false,
    });
    expect(invoke).toHaveBeenLastCalledWith("local_backup_preview", {
      contents: "{backup}",
    });

    invoke.mockResolvedValue({
      profile: {
        mode: "local",
        profile_id: "0194f0a0-0000-7000-8000-0000000000cc",
        base_currency: "USD",
        created_at: "2026-12-14T09:00:00.000Z",
      },
      counts,
    });
    await expect(nativeRestoreBackup("{backup}")).resolves.toEqual({
      profile: {
        mode: "local",
        profileId: "0194f0a0-0000-7000-8000-0000000000cc",
        baseCurrency: "USD",
        createdAt: "2026-12-14T09:00:00.000Z",
      },
      counts,
    });
    expect(invoke).toHaveBeenLastCalledWith("local_restore_backup", {
      contents: "{backup}",
    });
  });

  it("passes the optional backup passphrase only when present and maps the encrypted preview", async () => {
    const invoke = installBridge("core");
    invoke.mockResolvedValue({
      file_name: "fin-backup-2026-12-14.json",
      document: {
        kind: "fin-local-backup",
        schema_version: 2,
        encryption: {
          alg: "AES-256-GCM",
          kdf: "PBKDF2-HMAC-SHA256",
          iterations: 600000,
          salt: "AAECAwQFBgcICQoLDA0ODw==",
          nonce: "EBESExQVFhcYGRob",
        },
        ciphertext: "ZHcRqX/fzh6lmvupr5gBimpJNx6GNd4qV+Zb/KkExEI=",
      },
    });

    await nativeExportBackup("secret passphrase");
    expect(invoke).toHaveBeenLastCalledWith("local_export_backup", {
      passphrase: "secret passphrase",
    });

    invoke.mockResolvedValue({
      exported_at: "2026-12-14T10:00:00.000Z",
      app_version: "0.1.3",
      base_currency: "USD",
      counts: {
        accounts: 1,
        categories: 2,
        transactions: 3,
        subscriptions: 4,
        budgets: 5,
        goals: 6,
      },
      encrypted: true,
    });
    await expect(nativePreviewBackup("{encrypted}", "secret")).resolves.toMatchObject({
      encrypted: true,
    });
    expect(invoke).toHaveBeenLastCalledWith("local_backup_preview", {
      contents: "{encrypted}",
      passphrase: "secret",
    });

    invoke.mockResolvedValue({
      profile: {
        mode: "local",
        profile_id: "0194f0a0-0000-7000-8000-0000000000cc",
        base_currency: "USD",
        created_at: "2026-12-14T09:00:00.000Z",
      },
      counts: {
        accounts: 1,
        categories: 2,
        transactions: 3,
        subscriptions: 4,
        budgets: 5,
        goals: 6,
      },
    });
    await nativeRestoreBackup("{encrypted}", "secret");
    expect(invoke).toHaveBeenLastCalledWith("local_restore_backup", {
      contents: "{encrypted}",
      passphrase: "secret",
    });
  });

  it("rejects the backup wrappers without a bridge and shares the centralized file cap", async () => {
    expect(MAX_BACKUP_BYTES).toBe(MAX_FILE_BYTES);
    await expect(nativeExportBackup()).rejects.toThrow(NATIVE_UNAVAILABLE_MESSAGE);
    await expect(nativePreviewBackup("{}")).rejects.toThrow(NATIVE_UNAVAILABLE_MESSAGE);
    await expect(nativeRestoreBackup("{}")).rejects.toThrow(NATIVE_UNAVAILABLE_MESSAGE);
  });

  it("downloads the backup as a JSON blob with the native file name and defers URL revocation", async () => {
    vi.useFakeTimers();
    try {
      const createObjectURL = vi.fn((_blob: Blob) => "blob:fin-backup");
      const revokeObjectURL = vi.fn();
      const anchors: HTMLAnchorElement[] = [];
      Object.defineProperty(URL, "createObjectURL", {
        configurable: true,
        writable: true,
        value: createObjectURL,
      });
      Object.defineProperty(URL, "revokeObjectURL", {
        configurable: true,
        writable: true,
        value: revokeObjectURL,
      });
      const click = vi
        .spyOn(HTMLAnchorElement.prototype, "click")
        .mockImplementation(function (this: HTMLAnchorElement) {
          anchors.push(this);
        });

      downloadBackup({
        fileName: "fin-backup-2026-12-14.json",
        document: backupDocument,
      });

      expect(createObjectURL).toHaveBeenCalledTimes(1);
      const blob = createObjectURL.mock.calls[0]?.[0] as Blob;
      expect(blob.type).toBe("application/json");
      const payload = JSON.parse(await blob.text()) as { kind: string };
      expect(payload.kind).toBe("fin-local-backup");
      expect(anchors).toHaveLength(1);
      expect(anchors[0]?.download).toBe("fin-backup-2026-12-14.json");
      expect(anchors[0]?.href).toBe("blob:fin-backup");
      expect(revokeObjectURL).not.toHaveBeenCalled();

      vi.advanceTimersByTime(DOWNLOAD_REVOKE_DELAY_MS - 1);
      expect(revokeObjectURL).not.toHaveBeenCalled();

      vi.advanceTimersByTime(1);
      expect(revokeObjectURL).toHaveBeenCalledWith("blob:fin-backup");

      click.mockRestore();
    } finally {
      vi.useRealTimers();
    }
  });
});
