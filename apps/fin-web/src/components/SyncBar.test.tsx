import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { setAccessToken } from "../lib/api";
import type { TauriGlobal } from "../lib/native";
import { setLocalFallback } from "../lib/offline";

import { SyncBar } from "./SyncBar";

type InvokeMock = ReturnType<
  typeof vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>
>;

function installBridge(invoke: InvokeMock): InvokeMock {
  const tauri: TauriGlobal = { core: { invoke } };
  window.__TAURI__ = tauri;
  return invoke;
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

function renderBar() {
  return render(
    <MemoryRouter>
      <SyncBar />
    </MemoryRouter>,
  );
}

/** The offline gate keeps auto-sync off the mount path in these cases. */
function mountOffline(): void {
  Object.defineProperty(window.navigator, "onLine", {
    configurable: true,
    get: () => false,
  });
}

function mountOnline(): void {
  Object.defineProperty(window.navigator, "onLine", {
    configurable: true,
    get: () => true,
  });
}

function restoreConnection(): void {
  delete (window.navigator as { onLine?: boolean }).onLine;
}

const expectedBase = import.meta.env.VITE_API_URL || window.location.origin;

describe("SyncBar", () => {
  beforeEach(() => {
    setAccessToken(null);
    setLocalFallback(false);
    delete window.__TAURI__;
    restoreConnection();
  });

  afterEach(() => {
    cleanup();
    delete window.__TAURI__;
    restoreConnection();
    setAccessToken(null);
    setLocalFallback(false);
  });

  it("renders nothing in a plain browser", () => {
    const { container } = renderBar();
    expect(container.textContent).toBe("");
  });

  it("shows the pending mutation count from the local store", async () => {
    const invoke = installBridge(
      vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>(
        async () => ({ pending: 3, conflicts: 0, last_seq: 12, bootstrap_done: true }),
      ),
    );
    renderBar();

    expect(await screen.findByText("Pending 3")).toBeTruthy();
    expect(screen.getByText("Conflicts 0")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Sync now" })).toBeTruthy();
    expect(screen.queryByRole("link", { name: "Review conflicts" })).toBeNull();
    expect(invoke).toHaveBeenCalledWith("local_status");
  });

  it("links to the conflicts page when conflicts are waiting", async () => {
    installBridge(
      vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>(
        async () => ({ pending: 0, conflicts: 2, last_seq: 9, bootstrap_done: true }),
      ),
    );
    renderBar();

    expect(await screen.findByText("Conflicts 2")).toBeTruthy();
    const link = screen.getByRole("link", { name: "Review conflicts" });
    expect(link.getAttribute("href")).toBe("/conflicts");
  });

  it("runs a sync with the API base and the in-memory token, then refreshes the status", async () => {
    let status = { pending: 3, conflicts: 0, last_seq: 12, bootstrap_done: true };
    const gate = deferred<{
      bootstrapped: boolean;
      pushed: number;
      pulled: number;
      conflicts: number;
    }>();
    const invoke = vi.fn<
      (command: string, args?: Record<string, unknown>) => Promise<unknown>
    >(async (command) => {
      if (command === "local_status") {
        return status;
      }
      if (command === "local_sync") {
        return gate.promise;
      }
      throw new Error("unexpected command " + command);
    });
    installBridge(invoke);
    setAccessToken("token-1");
    mountOffline();
    renderBar();

    await screen.findByText("Pending 3");
    fireEvent.click(screen.getByRole("button", { name: "Sync now" }));

    const syncing = screen.getByRole("button", { name: "Syncing…" }) as HTMLButtonElement;
    expect(syncing.disabled).toBe(true);

    status = { pending: 0, conflicts: 0, last_seq: 42, bootstrap_done: true };
    gate.resolve({ bootstrapped: true, pushed: 2, pulled: 5, conflicts: 0 });

    expect(await screen.findByText("Pushed 2 · Pulled 5 · Conflicts 0")).toBeTruthy();
    expect(await screen.findByText("Pending 0")).toBeTruthy();
    expect(invoke).toHaveBeenCalledWith("local_sync", {
      baseUrl: expectedBase,
      accessToken: "token-1",
    });
    expect(invoke.mock.calls.filter((call) => call[0] === "local_status")).toHaveLength(2);
  });

  it("shows the command error when a sync fails", async () => {
    const invoke = vi.fn<
      (command: string, args?: Record<string, unknown>) => Promise<unknown>
    >(async (command) => {
      if (command === "local_status") {
        return { pending: 1, conflicts: 0, last_seq: 4, bootstrap_done: true };
      }
      throw "sync failed: connection refused";
    });
    installBridge(invoke);
    setAccessToken("token-1");
    mountOffline();
    renderBar();

    await screen.findByText("Pending 1");
    fireEvent.click(screen.getByRole("button", { name: "Sync now" }));

    expect(await screen.findByText("sync failed: connection refused")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Sync now" })).toBeTruthy();
    expect(invoke).toHaveBeenCalledTimes(2);
  });

  it("reports a status read failure instead of fake counts", async () => {
    installBridge(
      vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>(
        async () => Promise.reject("the local store is unavailable"),
      ),
    );
    renderBar();

    expect(await screen.findByText("the local store is unavailable")).toBeTruthy();
    expect(screen.queryByText(/^Pending /)).toBeNull();
  });

  it("asks the user to sign in again before syncing without a token", async () => {
    const invoke = vi.fn<
      (command: string, args?: Record<string, unknown>) => Promise<unknown>
    >(async () => ({ pending: 1, conflicts: 0, last_seq: 4, bootstrap_done: true }));
    installBridge(invoke);
    renderBar();

    await screen.findByText("Pending 1");
    fireEvent.click(screen.getByRole("button", { name: "Sync now" }));

    expect(await screen.findByText("Sign in again before syncing.")).toBeTruthy();
    expect(invoke.mock.calls.filter((call) => call[0] === "local_sync")).toHaveLength(0);
  });


  it("shows the device-copy notice while the server session is not restored", async () => {
    const invoke = vi.fn<
      (command: string, args?: Record<string, unknown>) => Promise<unknown>
    >(async () => ({ pending: 0, conflicts: 0, last_seq: 4, bootstrap_done: true }));
    installBridge(invoke);
    setLocalFallback(true);
    renderBar();

    expect(
      await screen.findByText("Server session not restored · showing the copy on this device"),
    ).toBeTruthy();
    const link = screen.getByRole("link", { name: "Connect" });
    expect(link.getAttribute("href")).toBe("/settings");
  });

  it("points a local profile at Settings instead of asking for a login", async () => {
    const invoke = vi.fn<
      (command: string, args?: Record<string, unknown>) => Promise<unknown>
    >(async (command) => {
      if (command === "local_profile") {
        return {
          mode: "local",
          profile_id: "profile-1",
          base_currency: "EUR",
          created_at: "2026-12-14T09:00:00.000Z",
        };
      }
      return { pending: 0, conflicts: 0, last_seq: 0, bootstrap_done: false };
    });
    installBridge(invoke);
    renderBar();

    await screen.findByText("Pending 0");
    fireEvent.click(screen.getByRole("button", { name: "Sync now" }));

    expect(
      await screen.findByText("Connect a server in Settings to sync this ledger."),
    ).toBeTruthy();
    expect(invoke.mock.calls.filter((call) => call[0] === "local_sync")).toHaveLength(0);
  });

  it("auto-syncs once when it mounts online with a session", async () => {
    let status = { pending: 1, conflicts: 0, last_seq: 4, bootstrap_done: true };
    const invoke = vi.fn<
      (command: string, args?: Record<string, unknown>) => Promise<unknown>
    >(async (command) => {
      if (command === "local_status") {
        return status;
      }
      if (command === "local_sync") {
        status = { pending: 0, conflicts: 0, last_seq: 9, bootstrap_done: true };
        return { bootstrapped: false, pushed: 1, pulled: 0, conflicts: 0 };
      }
      throw new Error("unexpected command " + command);
    });
    installBridge(invoke);
    setAccessToken("token-1");
    mountOnline();
    renderBar();

    expect(await screen.findByText("Pushed 1 · Pulled 0 · Conflicts 0")).toBeTruthy();
    expect(await screen.findByText("Pending 0")).toBeTruthy();
    expect(invoke.mock.calls.filter((call) => call[0] === "local_sync")).toEqual([
      ["local_sync", { baseUrl: expectedBase, accessToken: "token-1" }],
    ]);
  });

  it("auto-syncs again when the browser comes back online", async () => {
    const invoke = vi.fn<
      (command: string, args?: Record<string, unknown>) => Promise<unknown>
    >(async (command) => {
      if (command === "local_status") {
        return { pending: 2, conflicts: 0, last_seq: 3, bootstrap_done: true };
      }
      if (command === "local_sync") {
        return { bootstrapped: false, pushed: 2, pulled: 0, conflicts: 0 };
      }
      throw new Error("unexpected command " + command);
    });
    installBridge(invoke);
    setAccessToken("token-1");
    mountOffline();
    renderBar();

    await screen.findByText("Pending 2");
    expect(invoke.mock.calls.filter((call) => call[0] === "local_sync")).toHaveLength(0);

    mountOnline();
    fireEvent(window, new Event("online"));

    expect(await screen.findByText("Pushed 2 · Pulled 0 · Conflicts 0")).toBeTruthy();
    expect(invoke.mock.calls.filter((call) => call[0] === "local_sync")).toHaveLength(1);
  });
});
