import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { formatDateTime } from "../lib/format";
import type { TauriGlobal } from "../lib/native";

import { ConflictsPage } from "./ConflictsPage";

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

const firstConflict = {
  mutation_id: "mut-1",
  entity: "transaction",
  entity_id: "0194f0a0-0000-7000-8000-0000000000bb",
  op: "update",
  base_version: 2,
  server_version: 3,
  server_payload: { amount_minor: 1299, version: 3 },
  reason: "version_mismatch",
  created_at: "2026-12-01T10:30:00Z",
};

const secondConflict = {
  mutation_id: "mut-2",
  entity: "budget",
  entity_id: "0194f0a0-0000-7000-8000-0000000000cc",
  op: "delete",
  base_version: 1,
  server_version: null,
  server_payload: null,
  reason: "row_not_found",
  created_at: "2026-12-02T08:15:00Z",
};

describe("ConflictsPage", () => {
  beforeEach(() => {
    delete window.__TAURI__;
  });

  afterEach(() => {
    cleanup();
    delete window.__TAURI__;
  });

  it("explains that conflicts live in the desktop app when there is no bridge", () => {
    const { container } = render(<ConflictsPage />);

    expect(screen.getByText(/only available in the desktop app/i)).toBeTruthy();
    expect(screen.getByText(/server version wins/i)).toBeTruthy();
    expect(screen.queryAllByRole("button", { name: "Resolve" })).toHaveLength(0);
    expect(container.textContent).not.toContain("Loading conflicts");
  });

  it("lists every pending conflict with its entity, versions, reason and time", async () => {
    installBridge(
      vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>(
        async () => [firstConflict, secondConflict],
      ),
    );
    render(<ConflictsPage />);

    expect(await screen.findByText("transaction")).toBeTruthy();
    expect(screen.getByText(firstConflict.entity_id)).toBeTruthy();
    expect(screen.getByText("version_mismatch")).toBeTruthy();
    expect(screen.getByText("Base 2 · Server 3")).toBeTruthy();
    expect(screen.getByText(formatDateTime(firstConflict.created_at))).toBeTruthy();

    expect(screen.getByText("budget")).toBeTruthy();
    expect(screen.getByText("row_not_found")).toBeTruthy();
    expect(screen.getByText("Base 1 · Server unknown")).toBeTruthy();
    expect(screen.getAllByRole("button", { name: "Resolve" })).toHaveLength(2);
  });

  it("resolves one conflict with a pending state and reloads the list", async () => {
    let conflicts = [firstConflict];
    const gate = deferred<void>();
    const invoke = vi.fn<
      (command: string, args?: Record<string, unknown>) => Promise<unknown>
    >(async (command, args) => {
      if (command === "local_conflicts") {
        return conflicts;
      }
      if (command === "local_resolve_conflict") {
        await gate.promise;
        conflicts = [];
        return args;
      }
      throw new Error("unexpected command " + command);
    });
    installBridge(invoke);
    render(<ConflictsPage />);

    await screen.findByText("transaction");
    fireEvent.click(screen.getByRole("button", { name: "Resolve" }));

    const resolving = screen.getByRole("button", { name: "Resolving…" }) as HTMLButtonElement;
    expect(resolving.disabled).toBe(true);

    gate.resolve();
    expect(await screen.findByText("No pending conflicts")).toBeTruthy();
    expect(invoke).toHaveBeenCalledWith("local_resolve_conflict", { mutationId: "mut-1" });
    expect(invoke.mock.calls.filter((call) => call[0] === "local_conflicts")).toHaveLength(2);
  });

  it("shows an empty state when nothing conflicts", async () => {
    installBridge(
      vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>(
        async () => [],
      ),
    );
    render(<ConflictsPage />);

    expect(await screen.findByText("No pending conflicts")).toBeTruthy();
    expect(screen.queryAllByRole("button", { name: "Resolve" })).toHaveLength(0);
  });

  it("shows the command error when the conflict list cannot be read", async () => {
    installBridge(
      vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>(
        async () => Promise.reject("the local store is unavailable"),
      ),
    );
    render(<ConflictsPage />);

    expect(await screen.findByText("the local store is unavailable")).toBeTruthy();
    expect(screen.queryByText("No pending conflicts")).toBeNull();
  });
});
