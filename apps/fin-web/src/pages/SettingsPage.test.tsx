import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { DataExport } from "../lib/types";

const mocks = vi.hoisted(() => ({
  me: vi.fn(),
  devices: vi.fn(),
  exportData: vi.fn(),
  deleteAccount: vi.fn(),
  revokeDevice: vi.fn(),
  signOut: vi.fn(async () => undefined),
}));

vi.mock("../lib/api", () => ({
  api: {
    me: mocks.me,
    devices: mocks.devices,
    exportData: mocks.exportData,
    deleteAccount: mocks.deleteAccount,
    revokeDevice: mocks.revokeDevice,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    status: "authenticated",
    user: {
      id: "user-1",
      email: "user@example.com",
      base_currency: "EUR",
      created_at: "2026-01-01T09:00:00Z",
    },
    signIn: vi.fn(),
    signOut: mocks.signOut,
  }),
}));

import { SettingsPage } from "./SettingsPage";

const exportDocument: DataExport = {
  schema_version: 1,
  exported_at: "2026-12-11T09:30:00Z",
  user: {
    id: "user-1",
    email: "user@example.com",
    base_currency: "EUR",
    created_at: "2026-01-01T09:00:00Z",
  },
  accounts: [
    {
      id: "account-1",
      name: "Checking",
      type: "checking",
      currency: "EUR",
      institution: null,
      opening_balance_minor: 0,
      archived_at: null,
      version: 1,
      created_at: "2026-01-02T09:00:00Z",
      updated_at: "2026-01-02T09:00:00Z",
    },
  ],
  categories: [],
  transactions: [],
  subscriptions: [],
  budgets: [],
  goals: [],
};

const createObjectURL = vi.fn((_blob: Blob) => "blob:fin-export");
const revokeObjectURL = vi.fn();
const clickedAnchors: HTMLAnchorElement[] = [];

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={["/settings"]}>
        <Routes>
          <Route path="/settings" element={<SettingsPage />} />
          <Route path="/login" element={<p>Login screen</p>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

async function fillDeleteForm(confirm: string) {
  await screen.findByText("user@example.com");
  fireEvent.change(screen.getByLabelText("Password"), { target: { value: "hunter2" } });
  fireEvent.change(screen.getByLabelText("Type DELETE to confirm"), {
    target: { value: confirm },
  });
}

describe("SettingsPage data controls", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    clickedAnchors.length = 0;
    mocks.me.mockResolvedValue(exportDocument.user);
    mocks.devices.mockResolvedValue([]);
    mocks.exportData.mockResolvedValue(exportDocument);
    mocks.deleteAccount.mockResolvedValue(undefined);
    mocks.signOut.mockResolvedValue(undefined);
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
    vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      clickedAnchors.push(this);
    });
  });

  afterEach(() => {
    cleanup();
  });

  it("downloads the export as a dated JSON file and revokes the object URL", async () => {
    renderPage();

    fireEvent.click(await screen.findByRole("button", { name: "Export data" }));

    await waitFor(() => expect(mocks.exportData).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(createObjectURL).toHaveBeenCalledTimes(1));

    const blob = createObjectURL.mock.calls[0]?.[0] as Blob;
    expect(blob.type).toBe("application/json");
    const payload = JSON.parse(await blob.text()) as DataExport;
    expect(payload.schema_version).toBe(1);
    expect(payload.user.email).toBe("user@example.com");
    expect(payload.accounts).toHaveLength(1);

    expect(clickedAnchors).toHaveLength(1);
    expect(clickedAnchors[0]?.download).toBe("fin-export-2026-12-11.json");
    expect(clickedAnchors[0]?.href).toBe("blob:fin-export");
    expect(revokeObjectURL).toHaveBeenCalledWith("blob:fin-export");
  });

  it("shows an error banner when the export fails", async () => {
    mocks.exportData.mockRejectedValue(new Error("export is unavailable"));
    renderPage();

    fireEvent.click(await screen.findByRole("button", { name: "Export data" }));

    expect(await screen.findByText("export is unavailable")).toBeTruthy();
    expect(createObjectURL).not.toHaveBeenCalled();
    expect(revokeObjectURL).not.toHaveBeenCalled();
  });

  it("keeps deletion disabled until DELETE is typed and signs out afterwards", async () => {
    renderPage();
    await fillDeleteForm("");

    const button = screen.getByRole("button", { name: "Delete all data" }) as HTMLButtonElement;
    expect(button.disabled).toBe(true);

    fireEvent.change(screen.getByLabelText("Type DELETE to confirm"), {
      target: { value: "delete" },
    });
    expect(button.disabled).toBe(true);

    fireEvent.change(screen.getByLabelText("Type DELETE to confirm"), {
      target: { value: "DELETE" },
    });
    expect(button.disabled).toBe(false);

    fireEvent.click(button);

    await waitFor(() => expect(mocks.deleteAccount).toHaveBeenCalledTimes(1));
    expect(mocks.deleteAccount.mock.calls[0]?.[0]).toEqual({
      password: "hunter2",
      confirm: "DELETE",
    });
    expect(await screen.findByText("Login screen")).toBeTruthy();
    expect(mocks.signOut).toHaveBeenCalledTimes(1);
  });

  it("shows the API error for a wrong password and stays on the page", async () => {
    mocks.deleteAccount.mockRejectedValue(
      new Error("password or confirmation does not match"),
    );
    renderPage();
    await fillDeleteForm("DELETE");

    fireEvent.click(screen.getByRole("button", { name: "Delete all data" }));

    expect(await screen.findByText("password or confirmation does not match")).toBeTruthy();
    expect(mocks.signOut).not.toHaveBeenCalled();
    expect(screen.getByText("Your data")).toBeTruthy();
    expect(screen.queryByText("Login screen")).toBeNull();
  });
});
