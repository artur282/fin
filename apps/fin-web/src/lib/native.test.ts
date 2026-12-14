import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import {
  NATIVE_UNAVAILABLE_MESSAGE,
  nativeAvailable,
  nativeConflicts,
  nativeCreate,
  nativeDelete,
  nativeErrorMessage,
  nativeInit,
  nativeList,
  nativeLogin,
  nativeProfile,
  nativeResolveConflict,
  nativeServerEmpty,
  nativeSetBaseCurrency,
  nativeStatus,
  nativeSync,
  nativeUpdate,
  nativeUpload,
  nativeUseServer,
  type TauriGlobal,
} from "./native";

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
    });

    const login = await nativeLogin("https://fin.example.test", "demo@example.com", "secret");
    expect(login.user.email).toBe("demo@example.com");
    expect(login.tokens.access_token).toBe("token-1");
    expect(invoke).toHaveBeenCalledWith("local_login", {
      baseUrl: "https://fin.example.test",
      email: "demo@example.com",
      password: "secret",
    });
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
  });});
