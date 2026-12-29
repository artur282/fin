import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { DataExport } from "../lib/types";

const mocks = vi.hoisted(() => ({
  me: vi.fn(),
  devices: vi.fn(),
  exportData: vi.fn(),
  deleteAccount: vi.fn(),
  revokeDevice: vi.fn(),
  resendVerificationEmail: vi.fn(),
  fxRates: vi.fn(),
  accounts: vi.fn(async () => []),
  createFxRate: vi.fn(),
  updateFxRate: vi.fn(),
  deleteFxRate: vi.fn(),
  signOut: vi.fn(async () => undefined),
  applyProfile: vi.fn(),
  updateUser: vi.fn(),
  updateMe: vi.fn(),
  setBaseCurrency: vi.fn(),
  exportBackup: vi.fn(),
  previewBackup: vi.fn(),
  restoreBackup: vi.fn(),
  downloadBackup: vi.fn(),
  mode: "server" as string,
  serverSessionExpired: false,
  credentialNotice: null as string | null,
  profile: null as {
    mode: "local" | "server";
    profileId: string;
    baseCurrency: string;
    createdAt: string;
  } | null,
}));

vi.mock("../lib/api", () => ({
  api: {
    me: mocks.me,
    devices: mocks.devices,
    exportData: mocks.exportData,
    deleteAccount: mocks.deleteAccount,
    revokeDevice: mocks.revokeDevice,
    resendVerificationEmail: mocks.resendVerificationEmail,
    updateMe: mocks.updateMe,
    fxRates: mocks.fxRates,
    accounts: mocks.accounts,
    createFxRate: mocks.createFxRate,
    updateFxRate: mocks.updateFxRate,
    deleteFxRate: mocks.deleteFxRate,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    status: "authenticated",
    mode: mocks.mode,
    serverSessionExpired: mocks.serverSessionExpired,
    credentialNotice: mocks.credentialNotice,
    user: {
      id: "user-1",
      email: "user@example.com",
      base_currency: "EUR",
      preferred_language: "en",
      onboarding_completed: true,
      created_at: "2026-01-01T09:00:00Z",
    },
    profile: mocks.profile,
    signIn: vi.fn(),
    signOut: mocks.signOut,
    updateUser: mocks.updateUser,
    applyProfile: mocks.applyProfile,
  }),
}));

vi.mock("../lib/native", () => ({
  downloadBackup: mocks.downloadBackup,
  nativeErrorMessage: (error: unknown) => String(error),
  nativeExportBackup: mocks.exportBackup,
  nativeLogin: vi.fn(),
  nativePreviewBackup: mocks.previewBackup,
  nativeRestoreBackup: mocks.restoreBackup,
  nativeServerEmpty: vi.fn(),
  nativeSetBaseCurrency: mocks.setBaseCurrency,
  nativeUpload: vi.fn(),
  nativeUseServer: vi.fn(),
}));

import { MAX_FILE_BYTES, MAX_FILE_LABEL } from "../lib/constants";
import { DOWNLOAD_REVOKE_DELAY_MS } from "../lib/download";
import { RESTORE_LEDGER_CONFIRMATION, SettingsPage } from "./SettingsPage";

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
  fx_rates: [],
};

const fxRate = {
  id: "fx-1",
  from_currency: "USD",
  to_currency: "EUR",
  rate_date: "2026-12-01",
  rate_micros: 1_080_000,
  version: 1,
  created_at: "2026-12-01T09:00:00Z",
  updated_at: "2026-12-01T09:00:00Z",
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
    mocks.credentialNotice = null;
    mocks.mode = "server";
    mocks.serverSessionExpired = false;
    mocks.me.mockResolvedValue(exportDocument.user);
    mocks.devices.mockResolvedValue([]);
    mocks.exportData.mockResolvedValue(exportDocument);
    mocks.deleteAccount.mockResolvedValue(undefined);
    mocks.resendVerificationEmail.mockReset();
    mocks.updateUser.mockReset();
    mocks.updateMe.mockReset();
    mocks.updateMe.mockImplementation(async (patch: Record<string, unknown>) => ({
      ...exportDocument.user,
      preferred_language: "en",
      onboarding_completed: true,
      ...patch,
    }));
    mocks.fxRates.mockResolvedValue([]);
    mocks.createFxRate.mockResolvedValue(undefined);
    mocks.deleteFxRate.mockResolvedValue(undefined);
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
    vi.useRealTimers();
    cleanup();
  });

  it("downloads the export as a dated JSON file, acknowledges it and revokes the object URL later", async () => {
    renderPage();
    const exportButton = await screen.findByRole("button", { name: "Export data" });
    vi.useFakeTimers();
    try {
      await act(async () => {
        fireEvent.click(exportButton);
        await vi.advanceTimersByTimeAsync(0);
        await vi.advanceTimersByTimeAsync(0);
      });

      expect(mocks.exportData).toHaveBeenCalledTimes(1);
      expect(createObjectURL).toHaveBeenCalledTimes(1);

      const blob = createObjectURL.mock.calls[0]?.[0] as Blob;
      expect(blob.type).toBe("application/json");
      const payload = JSON.parse(await blob.text()) as DataExport;
      expect(payload.schema_version).toBe(1);
      expect(payload.user.email).toBe("user@example.com");
      expect(payload.accounts).toHaveLength(1);

      expect(clickedAnchors).toHaveLength(1);
      expect(clickedAnchors[0]?.download).toBe("fin-export-2026-12-11.json");
      expect(clickedAnchors[0]?.href).toBe("blob:fin-export");
      expect(
        screen.getByText(
          "Download started for fin-export-2026-12-11.json. Check your browser downloads to confirm the file was saved.",
        ),
      ).toBeTruthy();
      expect(screen.queryByText(/^Saved /)).toBeNull();
      expect(revokeObjectURL).not.toHaveBeenCalled();

      vi.advanceTimersByTime(DOWNLOAD_REVOKE_DELAY_MS - 1);
      expect(revokeObjectURL).not.toHaveBeenCalled();

      vi.advanceTimersByTime(1);
      expect(revokeObjectURL).toHaveBeenCalledWith("blob:fin-export");
    } finally {
      vi.useRealTimers();
    }
  });

  it("shows an error banner when the export fails", async () => {
    mocks.exportData.mockRejectedValue(new Error("export is unavailable"));
    renderPage();

    fireEvent.click(await screen.findByRole("button", { name: "Export data" }));

    expect(await screen.findByText("export is unavailable")).toBeTruthy();
    expect(createObjectURL).not.toHaveBeenCalled();
    expect(revokeObjectURL).not.toHaveBeenCalled();
  });

  it("saves preferred language and base currency through PATCH /v1/me", async () => {
    renderPage();
    await screen.findByText("user@example.com");

    expect(
      screen.getByRole("link", { name: "Run setup tour" }).getAttribute("href"),
    ).toBe("/onboarding");

    fireEvent.change(screen.getByLabelText("Preferred language"), {
      target: { value: "es" },
    });
    fireEvent.change(screen.getByLabelText("Default currency"), {
      target: { value: "usd" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save preferences" }));

    await waitFor(() =>
      expect(mocks.updateMe).toHaveBeenCalledWith({
        preferred_language: "es",
        base_currency: "USD",
      }),
    );
    expect(mocks.updateUser).toHaveBeenCalledWith(
      expect.objectContaining({
        preferred_language: "es",
        base_currency: "USD",
      }),
    );
    expect(await screen.findByText("Preferences saved.")).toBeTruthy();
  });

  it("rejects an invalid base currency before saving preferences", async () => {
    renderPage();
    await screen.findByText("user@example.com");

    fireEvent.change(screen.getByLabelText("Default currency"), {
      target: { value: "US" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save preferences" }));

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Currency must be a 3-10 character uppercase code.",
    );
    expect(mocks.updateMe).not.toHaveBeenCalled();
  });

  it("resends the verification email from the profile card", async () => {
    mocks.resendVerificationEmail.mockResolvedValue({
      message: "if the account exists and is unverified, a verification link has been sent",
    });
    renderPage();
    await screen.findByText("user@example.com");

    fireEvent.click(screen.getByRole("button", { name: "Resend verification email" }));

    await waitFor(() =>
      expect(mocks.resendVerificationEmail).toHaveBeenCalledTimes(1),
    );
    expect(mocks.resendVerificationEmail.mock.calls[0]?.[0]).toEqual({
      email: "user@example.com",
    });
    expect(
      await screen.findByText(
        "if the account exists and is unverified, a verification link has been sent",
      ),
    ).toBeTruthy();
  });

  it("shows the typed error when resending verification fails", async () => {
    mocks.resendVerificationEmail.mockRejectedValue(new Error("rate limit exceeded"));
    renderPage();
    await screen.findByText("user@example.com");

    fireEvent.click(screen.getByRole("button", { name: "Resend verification email" }));

    expect(await screen.findByText("rate limit exceeded")).toBeTruthy();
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

describe("SettingsPage FX rates in server mode", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.mode = "server";
    mocks.serverSessionExpired = false;
    mocks.credentialNotice = null;
    mocks.me.mockResolvedValue(exportDocument.user);
    mocks.devices.mockResolvedValue([]);
    mocks.fxRates.mockResolvedValue([]);
    mocks.accounts.mockReset();
    mocks.accounts.mockResolvedValue([]);
    mocks.createFxRate.mockResolvedValue(undefined);
    mocks.deleteFxRate.mockResolvedValue(undefined);
  });

  afterEach(() => {
    cleanup();
  });

  function fillRate(from: string, to: string, rate: string, date: string) {
    fireEvent.change(screen.getByLabelText("From currency"), { target: { value: from } });
    fireEvent.change(screen.getByLabelText("To currency"), { target: { value: to } });
    fireEvent.change(screen.getByLabelText("Rate"), { target: { value: rate } });
    fireEvent.change(screen.getByLabelText("Date"), { target: { value: date } });
  }

  it("lists stored rates and parses a decimal rate into integer micros", async () => {
    mocks.fxRates.mockResolvedValue([fxRate]);
    mocks.createFxRate.mockResolvedValue({
      ...fxRate,
      id: "fx-2",
      from_currency: "EUR",
      to_currency: "GBP",
      rate_date: "2026-12-02",
      rate_micros: 125_000,
    });
    renderPage();

    await screen.findByText("1 USD = 1.08 EUR");
    expect((screen.getByLabelText("From currency") as HTMLInputElement).value).toBe("EUR");
    expect(screen.getByLabelText("To currency")).toBeTruthy();
    expect(screen.getByLabelText("Rate")).toBeTruthy();
    expect(screen.getByLabelText("Date")).toBeTruthy();
    expect(screen.getByLabelText("Source")).toBeTruthy();

    fireEvent.change(screen.getByLabelText("From currency"), { target: { value: "eur" } });
    fireEvent.change(screen.getByLabelText("To currency"), { target: { value: "gbp" } });
    fireEvent.change(screen.getByLabelText("Rate"), { target: { value: "0.125" } });
    fireEvent.change(screen.getByLabelText("Date"), {
      target: { value: "2026-12-02" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Add FX rate" }));

    await waitFor(() =>
      expect(mocks.createFxRate).toHaveBeenCalledWith({
        from_currency: "EUR",
        to_currency: "GBP",
        rate_date: "2026-12-02",
        rate_micros: 125_000,
        source: "manual",
      }),
    );
  });

  it("rejects invalid rate input with a clear validation error and calls nothing", async () => {
    renderPage();
    await screen.findByText("No FX rates yet");

    fillRate("USD", "EUR", "1.1234567", "2026-12-01");
    fireEvent.click(screen.getByRole("button", { name: "Add FX rate" }));
    expect(
      await screen.findByRole("alert"),
    ).toHaveProperty(
      "textContent",
      "Rate must be a positive decimal with at most 6 decimal places",
    );
    expect(mocks.createFxRate).not.toHaveBeenCalled();

    fillRate("USD", "USD", "1.1", "2026-12-01");
    fireEvent.click(screen.getByRole("button", { name: "Add FX rate" }));
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "From and to currencies must differ.",
    );
    expect(mocks.createFxRate).not.toHaveBeenCalled();

    fillRate("US", "EUR", "0", "2026-12-01");
    fireEvent.click(screen.getByRole("button", { name: "Add FX rate" }));
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "From currency must be a 3-10 character uppercase code.",
    );
    expect(mocks.createFxRate).not.toHaveBeenCalled();
  });

  it("deletes a rate after confirmation", async () => {
    mocks.fxRates.mockResolvedValue([fxRate]);
    const confirm = vi.spyOn(window, "confirm").mockReturnValue(true);
    renderPage();

    await screen.findByText("1 USD = 1.08 EUR");
    fireEvent.click(
      screen.getByRole("button", { name: "Delete FX rate USD/EUR 2026-12-01" }),
    );

    await waitFor(() => expect(mocks.deleteFxRate).toHaveBeenCalledWith("fx-1"));
    confirm.mockRestore();
  });
});

describe("SettingsPage with a server session fallback", () => {
  beforeEach(() => {
    mocks.mode = "server";
    mocks.serverSessionExpired = true;
    mocks.profile = null;
    mocks.me.mockReset();
  });

  afterEach(() => {
    mocks.serverSessionExpired = false;
    mocks.mode = "server";
    cleanup();
  });

  it("says the session is not restored and offers the connect form", () => {
    renderPage();

    expect(screen.getByText("Server session not restored")).toBeTruthy();
    expect(screen.getByRole("status").textContent).toContain(
      "showing the copy saved on this device",
    );
    expect(screen.getByRole("button", { name: "Connect" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "Sign out" })).toBeTruthy();
    expect(screen.queryByText("Devices")).toBeNull();
    expect(screen.queryByText("Delete all data")).toBeNull();
    expect(
      screen.queryByText("Backup"),
      "a server profile keeps the server export and has no local backup card",
    ).toBeNull();
    expect(mocks.me).not.toHaveBeenCalled();
  });
});

describe("SettingsPage in local mode", () => {
  beforeEach(() => {
    mocks.mode = "local";
    mocks.profile = {
      mode: "local",
      profileId: "0194f0a0-0000-7000-8000-0000000000cc",
      baseCurrency: "EUR",
      createdAt: "2026-12-14T09:00:00.000Z",
    };
    mocks.applyProfile.mockReset();
    mocks.setBaseCurrency.mockReset();
    mocks.me.mockReset();
    mocks.exportBackup.mockReset();
    mocks.previewBackup.mockReset();
    mocks.restoreBackup.mockReset();
    mocks.downloadBackup.mockReset();
    mocks.fxRates.mockReset();
    mocks.fxRates.mockResolvedValue([]);
    mocks.accounts.mockReset();
    mocks.accounts.mockResolvedValue([]);
    mocks.createFxRate.mockReset();
    mocks.createFxRate.mockResolvedValue(undefined);
    mocks.deleteFxRate.mockReset();
    mocks.deleteFxRate.mockResolvedValue(undefined);
  });

  afterEach(() => {
    mocks.mode = "server";
    mocks.profile = null;
    localStorage.clear();
    cleanup();
  });

  it("saves the local language and links to the setup tour", () => {
    renderPage();

    expect(
      screen.getByRole("link", { name: "Run setup tour" }).getAttribute("href"),
    ).toBe("/onboarding");
    fireEvent.change(screen.getByLabelText("Preferred language"), {
      target: { value: "es" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save language" }));

    expect(screen.getByText("Language saved.")).toBeTruthy();
    expect(mocks.updateUser).toHaveBeenCalledWith(
      expect.objectContaining({ preferred_language: "es" }),
    );
    expect(
      JSON.parse(
        localStorage.getItem(
          "fin:onboarding:0194f0a0-0000-7000-8000-0000000000cc",
        ) ?? "{}",
      ),
    ).toMatchObject({ language: "es" });
  });

  it("shows the local profile and hides the server-only cards", () => {
    renderPage();

    expect(screen.getByText("Local profile")).toBeTruthy();
    expect(screen.getByText(/0194f0a0-0000-7000-8000-0000000000cc/)).toBeTruthy();
    expect(screen.getByLabelText("Default currency")).toBeTruthy();
    expect(screen.getByText("Connect to a server")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Sign out" })).toBeTruthy();
    expect(screen.getByText("AI providers")).toBeTruthy();
    expect(
      screen.getByText(/The API key is stored in the OS keyring on this device/),
    ).toBeTruthy();
    expect(
      screen.getByRole("link", { name: "Manage AI providers" }).getAttribute("href"),
    ).toBe("/settings/ai");

    expect(screen.queryByText("Devices")).toBeNull();
    expect(screen.queryByText("Your data")).toBeNull();
    expect(screen.queryByText("Delete all data")).toBeNull();
    expect(mocks.me).not.toHaveBeenCalled();
  });

  it("shows and edits local FX rates through the shared card", async () => {
    mocks.fxRates.mockResolvedValue([fxRate]);
    const confirm = vi.spyOn(window, "confirm").mockReturnValue(true);
    renderPage();

    expect(screen.getByText("FX rates")).toBeTruthy();
    await screen.findByText("1 USD = 1.08 EUR");

    fireEvent.click(
      screen.getByRole("button", { name: "Delete FX rate USD/EUR 2026-12-01" }),
    );
    await waitFor(() => expect(mocks.deleteFxRate).toHaveBeenCalledWith("fx-1"));

    fireEvent.change(screen.getByLabelText("From currency"), { target: { value: "GBP" } });
    fireEvent.change(screen.getByLabelText("To currency"), { target: { value: "EUR" } });
    fireEvent.change(screen.getByLabelText("Rate"), { target: { value: "1.25" } });
    fireEvent.change(screen.getByLabelText("Date"), {
      target: { value: "2026-12-03" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Add FX rate" }));

    await waitFor(() =>
      expect(mocks.createFxRate).toHaveBeenCalledWith({
        from_currency: "GBP",
        to_currency: "EUR",
        rate_date: "2026-12-03",
        rate_micros: 1_250_000,
        source: "manual",
      }),
    );
    confirm.mockRestore();
  });

  it("saves a new base currency through the native command", async () => {
    mocks.setBaseCurrency.mockResolvedValue({
      ...mocks.profile,
      baseCurrency: "USD",
    });
    renderPage();

    fireEvent.change(screen.getByLabelText("Default currency"), {
      target: { value: "usd" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save default currency" }));

    await waitFor(() => expect(mocks.setBaseCurrency).toHaveBeenCalledWith("usd"));
    await waitFor(() =>
      expect(mocks.applyProfile).toHaveBeenCalledWith({
        ...mocks.profile,
        baseCurrency: "USD",
      }),
    );
  });

  it("reports a rejected currency and keeps the form", async () => {
    mocks.setBaseCurrency.mockRejectedValue(
      "invalid write payload: currency must be a 3-10 character uppercase code",
    );
    renderPage();

    fireEvent.click(screen.getByRole("button", { name: "Save default currency" }));

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "invalid write payload: currency must be a 3-10 character uppercase code",
    );
    expect(mocks.applyProfile).not.toHaveBeenCalled();
  });

  const backupDocument = {
    app: "fin",
    kind: "fin-local-backup",
    schema_version: 1,
    exported_at: "2026-12-14T10:00:00.000Z",
    app_version: "0.1.3",
    profile: {
      profile_id: "0194f0a0-0000-7000-8000-0000000000cc",
      base_currency: "USD",
    },
    accounts: [],
    categories: [],
    transactions: [],
    subscriptions: [],
    budgets: [],
    goals: [],
  };

  const backupCounts = {
    accounts: 2,
    categories: 3,
    transactions: 4,
    subscriptions: 5,
    budgets: 6,
    goals: 7,
  };

  const backupPreview = {
    exportedAt: "2026-12-14T10:00:00.000Z",
    appVersion: "0.1.3",
    baseCurrency: "USD",
    counts: backupCounts,
    encrypted: false,
  };

  const backupFileName = "fin-backup-2026-12-14.json";

  function exportBackupResult() {
    return { fileName: backupFileName, document: backupDocument };
  }

  function selectBackup(size?: number) {
    const contents = JSON.stringify(backupDocument);
    const input = screen.getByLabelText("Restore backup") as HTMLInputElement;
    const file = new File([contents], backupFileName, { type: "application/json" });
    if (size !== undefined) {
      Object.defineProperty(file, "size", { value: size });
    }
    fireEvent.change(input, { target: { files: [file] } });
    return contents;
  }

  it("shows a backup card with export and restore controls", () => {
    renderPage();

    expect(screen.getByText("Backup")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Export backup" })).toBeTruthy();
    expect(screen.getByLabelText("Restore backup")).toBeTruthy();
    expect(screen.getByLabelText("Export passphrase (optional)")).toBeTruthy();
    expect(screen.getByLabelText("Restore passphrase (optional)")).toBeTruthy();
    expect(screen.getAllByText(/plaintext/).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/cannot be recovered/).length).toBeGreaterThan(0);
    expect(screen.getByText(new RegExp(`up to ${MAX_FILE_LABEL}`))).toBeTruthy();
    expect(mocks.exportBackup).not.toHaveBeenCalled();
  });

  it("downloads the exported document and acknowledges the started download by file name", async () => {
    mocks.exportBackup.mockResolvedValue(exportBackupResult());
    renderPage();

    fireEvent.click(screen.getByRole("button", { name: "Export backup" }));

    await waitFor(() =>
      expect(mocks.downloadBackup).toHaveBeenCalledWith(exportBackupResult()),
    );
    expect(await screen.findByText(/Download started for fin-backup-2026-12-14\.json/)).toBeTruthy();
    expect(screen.queryByText(/^Saved /)).toBeNull();
  });

  it("shows the typed error when the export is refused", async () => {
    mocks.exportBackup.mockRejectedValue(
      "local backup is available only for a local profile; this device is connected to a server",
    );
    renderPage();

    fireEvent.click(screen.getByRole("button", { name: "Export backup" }));

    expect(
      await screen.findByText(
        "local backup is available only for a local profile; this device is connected to a server",
      ),
    ).toBeTruthy();
    expect(mocks.downloadBackup).not.toHaveBeenCalled();
  });

  it("previews a selected file and needs the confirmation before restoring", async () => {
    mocks.previewBackup.mockResolvedValue(backupPreview);
    mocks.restoreBackup.mockResolvedValue({
      profile: { ...mocks.profile, baseCurrency: "USD" },
      counts: backupCounts,
    });
    renderPage();

    const contents = selectBackup();

    await waitFor(() => expect(mocks.previewBackup).toHaveBeenCalledWith(contents, ""));
    const preview = await screen.findByTestId("backup-preview");
    expect(preview.textContent).toContain("2 accounts");
    expect(preview.textContent).toContain("7 goals");
    expect(preview.textContent).toContain("USD");
    expect(mocks.restoreBackup).not.toHaveBeenCalled();

    const confirm = vi.spyOn(window, "confirm").mockReturnValue(false);
    fireEvent.click(screen.getByRole("button", { name: "Restore ledger" }));
    expect(confirm).toHaveBeenCalledWith(RESTORE_LEDGER_CONFIRMATION);
    expect(mocks.restoreBackup).not.toHaveBeenCalled();

    confirm.mockReturnValue(true);
    fireEvent.click(screen.getByRole("button", { name: "Restore ledger" }));

    await waitFor(() => expect(mocks.restoreBackup).toHaveBeenCalledWith(contents, ""));
    await waitFor(() =>
      expect(mocks.applyProfile).toHaveBeenCalledWith({
        ...mocks.profile,
        baseCurrency: "USD",
      }),
    );
    expect(await screen.findByText(/Restored the ledger from fin-backup/)).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Restore ledger" })).toBeNull();
    confirm.mockRestore();
  });

  it("cancels a previewed restore without touching the ledger", async () => {
    mocks.previewBackup.mockResolvedValue(backupPreview);
    renderPage();

    selectBackup();
    await screen.findByTestId("backup-preview");

    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

    expect(screen.queryByTestId("backup-preview")).toBeNull();
    expect(mocks.restoreBackup).not.toHaveBeenCalled();
    expect(mocks.applyProfile).not.toHaveBeenCalled();
  });

  it("rejects a file over the centralized size limit before reading it", async () => {
    renderPage();

    selectBackup(MAX_FILE_BYTES + 1);

    expect(
      await screen.findByText(`The backup file is larger than ${MAX_FILE_LABEL}.`),
    ).toBeTruthy();
    expect(mocks.previewBackup).not.toHaveBeenCalled();
    expect(mocks.restoreBackup).not.toHaveBeenCalled();
  });

  it("shows the typed error and keeps the preview when the restore fails", async () => {
    mocks.previewBackup.mockResolvedValue(backupPreview);
    mocks.restoreBackup.mockRejectedValue(
      "invalid backup: transactions[0].account_id: no account 0194f0a0-0000-7000-8000-0000000000ff in this backup",
    );
    renderPage();

    selectBackup();
    await screen.findByTestId("backup-preview");
    const confirm = vi.spyOn(window, "confirm").mockReturnValue(true);
    fireEvent.click(screen.getByRole("button", { name: "Restore ledger" }));

    expect(
      await screen.findByText(
        "invalid backup: transactions[0].account_id: no account 0194f0a0-0000-7000-8000-0000000000ff in this backup",
      ),
    ).toBeTruthy();
    expect(mocks.applyProfile).not.toHaveBeenCalled();
    expect(screen.getByTestId("backup-preview")).toBeTruthy();
    confirm.mockRestore();
  });

  it("encrypts the export when a passphrase is entered and warns it cannot be recovered", async () => {
    const encryptedDocument = {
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
    };
    mocks.exportBackup.mockResolvedValue({
      fileName: backupFileName,
      document: encryptedDocument,
    });
    renderPage();

    fireEvent.change(screen.getByLabelText("Export passphrase (optional)"), {
      target: { value: "secret passphrase" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Export backup" }));

    await waitFor(() =>
      expect(mocks.exportBackup).toHaveBeenCalledWith("secret passphrase"),
    );
    expect(mocks.downloadBackup).toHaveBeenCalledWith({
      fileName: backupFileName,
      document: encryptedDocument,
    });
    expect(
      await screen.findByText(/The file is encrypted; if you lose the passphrase it cannot be recovered/),
    ).toBeTruthy();
  });

  it("keeps the plaintext v1 warning when the export passphrase is empty", async () => {
    mocks.exportBackup.mockResolvedValue(exportBackupResult());
    renderPage();

    fireEvent.click(screen.getByRole("button", { name: "Export backup" }));

    await waitFor(() => expect(mocks.exportBackup).toHaveBeenCalledWith(""));
    expect(await screen.findByText(/The file is plaintext: keep it somewhere safe/)).toBeTruthy();
  });

  it("previews and restores an encrypted backup with the restore passphrase", async () => {
    mocks.previewBackup.mockResolvedValue({ ...backupPreview, encrypted: true });
    mocks.restoreBackup.mockResolvedValue({
      profile: { ...mocks.profile, baseCurrency: "USD" },
      counts: backupCounts,
    });
    renderPage();

    fireEvent.change(screen.getByLabelText("Restore passphrase (optional)"), {
      target: { value: "secret passphrase" },
    });
    const contents = selectBackup();

    await waitFor(() =>
      expect(mocks.previewBackup).toHaveBeenCalledWith(contents, "secret passphrase"),
    );
    const preview = await screen.findByTestId("backup-preview");
    expect(preview.textContent).toContain("The file is encrypted.");

    const confirm = vi.spyOn(window, "confirm").mockReturnValue(true);
    fireEvent.click(screen.getByRole("button", { name: "Restore ledger" }));

    await waitFor(() =>
      expect(mocks.restoreBackup).toHaveBeenCalledWith(contents, "secret passphrase"),
    );
    await waitFor(() => expect(mocks.applyProfile).toHaveBeenCalledTimes(1));
    confirm.mockRestore();
  });

  it("shows the typed wrong-passphrase error and keeps the ledger untouched", async () => {
    mocks.previewBackup.mockRejectedValue(
      "The passphrase is wrong or the backup file is corrupted",
    );
    renderPage();

    fireEvent.change(screen.getByLabelText("Restore passphrase (optional)"), {
      target: { value: "wrong" },
    });
    selectBackup();

    expect(
      await screen.findByText("The passphrase is wrong or the backup file is corrupted"),
    ).toBeTruthy();
    expect(screen.queryByTestId("backup-preview")).toBeNull();
    expect(mocks.restoreBackup).not.toHaveBeenCalled();
    expect(mocks.applyProfile).not.toHaveBeenCalled();
  });
});

describe("SettingsPage desktop server credentials", () => {
  beforeEach(() => {
    mocks.mode = "server";
    mocks.serverSessionExpired = false;
    mocks.credentialNotice =
      "Server credentials could not be saved in the OS keyring; this session stays in memory until you sign out or restart.";
    mocks.me.mockResolvedValue(exportDocument.user);
    mocks.devices.mockResolvedValue([]);
    mocks.fxRates.mockReset();
    mocks.fxRates.mockResolvedValue([]);
    mocks.accounts.mockReset();
    mocks.accounts.mockResolvedValue([]);
  });

  afterEach(() => {
    mocks.credentialNotice = null;
    cleanup();
  });

  it("shows the memory-only keyring notice in server settings", () => {
    renderPage();

    expect(
      screen
        .getAllByRole("status")
        .some((node) => (node.textContent ?? "").includes("stays in memory")),
    ).toBe(true);
  });
});

