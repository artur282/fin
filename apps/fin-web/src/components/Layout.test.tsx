import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { TauriGlobal } from "../lib/native";

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    status: "authenticated",
    user: {
      id: "0194f0a0-0000-7000-8000-000000000001",
      email: "demo@example.com",
      base_currency: "EUR",
      created_at: "2026-01-01T00:00:00Z",
    },
    signIn: () => undefined,
    signOut: async () => undefined,
  }),
}));

import { AppShell } from "./Layout";

type InvokeMock = ReturnType<
  typeof vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>
>;

function installBridge(invoke: InvokeMock): InvokeMock {
  const tauri: TauriGlobal = { core: { invoke } };
  window.__TAURI__ = tauri;
  return invoke;
}

function renderShell(path = "/budgets") {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route element={<AppShell />}>
          <Route path="/budgets" element={<p>Budgets body</p>} />
        </Route>
      </Routes>
    </MemoryRouter>,
  );
}

const browserNavLabels = [
  "Dashboard",
  "Accounts",
  "Categories",
  "Transactions",
  "Receipts",
  "Subscriptions",
  "Budgets",
  "Goals",
  "Reports",
  "Forecast",
  "Plan",
  "Framework",
  "Imports",
  "Ask",
  "Settings",
];

describe("Layout navigation", () => {
  beforeEach(() => {
    delete window.__TAURI__;
  });

  afterEach(() => {
    cleanup();
    delete window.__TAURI__;
  });

  it("keeps the browser navigation exactly as it is today", () => {
    renderShell();

    const mainNav = screen.getByRole("navigation", { name: "Main" });
    const links = within(mainNav).getAllByRole("link");
    expect(links.map((link) => link.textContent)).toEqual(browserNavLabels);
    expect(
      within(mainNav).getByRole("link", { name: "Receipts" }).getAttribute("href"),
    ).toBe("/receipts");
    expect(within(mainNav).queryByRole("link", { name: "Conflicts" })).toBeNull();

    const mobilePrimary = screen.getByRole("navigation", { name: "Primary mobile" });
    expect(within(mobilePrimary).getAllByRole("link").map((link) => link.textContent)).toEqual([
      "Home",
      "Moves",
      "Budgets",
      "Reports",
      "Ask",
    ]);
  });

  it("adds the Conflicts item to the desktop nav only with the native bridge", async () => {
    installBridge(
      vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>(
        async () => ({ pending: 0, conflicts: 0, last_seq: 0, bootstrap_done: true }),
      ),
    );
    renderShell();

    await screen.findByText("Pending 0");
    const mainNav = screen.getByRole("navigation", { name: "Main" });
    const conflictsLink = within(mainNav).getByRole("link", { name: "Conflicts" });
    expect(conflictsLink.getAttribute("href")).toBe("/conflicts");
    expect(
      within(mainNav)
        .getAllByRole("link")
        .map((link) => link.textContent),
    ).toEqual([...browserNavLabels.slice(0, -1), "Conflicts", "Settings"]);

    const mobilePrimary = screen.getByRole("navigation", { name: "Primary mobile" });
    expect(within(mobilePrimary).getAllByRole("link")).toHaveLength(5);
    expect(within(mobilePrimary).queryByRole("link", { name: "Conflicts" })).toBeNull();
  });

  it("moves focus into the mobile menu and makes the shell inert while open", async () => {
    renderShell();

    fireEvent.click(screen.getByRole("button", { name: "Open menu" }));

    expect(screen.getByRole("button", { name: "Close" })).toBe(document.activeElement);
    expect(
      screen.getByRole("navigation", { name: "Primary mobile" }).hasAttribute("inert"),
    ).toBe(true);

    fireEvent.keyDown(document, { key: "Escape" });

    expect(screen.queryByRole("dialog", { name: "Menu" })).toBeNull();
    expect(screen.getByRole("button", { name: "Open menu" })).toBe(document.activeElement);
  });

  it("adds the Conflicts item to the mobile menu with the native bridge", async () => {
    installBridge(
      vi.fn<(command: string, args?: Record<string, unknown>) => Promise<unknown>>(
        async () => ({ pending: 0, conflicts: 0, last_seq: 0, bootstrap_done: true }),
      ),
    );
    renderShell();

    await screen.findByText("Pending 0");
    fireEvent.click(screen.getByRole("button", { name: "Open menu" }));

    const mobileMain = screen.getByRole("navigation", { name: "Mobile main" });
    const conflictsLink = within(mobileMain).getByRole("link", { name: "Conflicts" });
    expect(conflictsLink.getAttribute("href")).toBe("/conflicts");
    expect(within(mobileMain).getAllByRole("link")).toHaveLength(
      browserNavLabels.length + 1,
    );
  });
});
