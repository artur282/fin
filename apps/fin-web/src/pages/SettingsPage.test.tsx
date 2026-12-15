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
  applyProfile: vi.fn(),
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
      created_at: "2026-01-01T09:00:00Z",
    },
    profile: mocks.profile,
    signIn: vi.fn(),
    signOut: mocks.signOut,
    applyProfile: mocks.applyProfile,
  }),
}));

vi.mock("../lib/native", () => ({
  MAX_BACKUP_BYTES: 10 * 1024 * 1024,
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
  });

  afterEach(() => {
    mocks.mode = "server";
    mocks.profile = null;
    cleanup();
  });

  it("shows the local profile and hides the server-only cards", () => {
    renderPage();

    expect(screen.getByText("Local profile")).toBeTruthy();
    expect(screen.getByText(/0194f0a0-0000-7000-8000-0000000000cc/)).toBeTruthy();
    expect(screen.getByLabelText("Base currency")).toBeTruthy();
    expect(screen.getByText("Connect to a server")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Sign out" })).toBeTruthy();

    expect(screen.queryByText("Devices")).toBeNull();
    expect(screen.queryByText("Your data")).toBeNull();
    expect(screen.queryByText("Delete all data")).toBeNull();
    expect(mocks.me).not.toHaveBeenCalled();
  });

  it("saves a new base currency through the native command", async () => {
    mocks.setBaseCurrency.mockResolvedValue({
      ...mocks.profile,
      baseCurrency: "USD",
    });
    renderPage();

    fireEvent.change(screen.getByLabelText("Base currency"), {
      target: { value: "usd" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save base currency" }));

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
      "invalid write payload: currency must be a three-letter ISO-4217 code",
    );
    renderPage();

    fireEvent.click(screen.getByRole("button", { name: "Save base currency" }));

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "invalid write payload: currency must be a three-letter ISO-4217 code",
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
    expect(mocks.exportBackup).not.toHaveBeenCalled();
  });

  it("downloads the exported document and reports the file name", async () => {
    mocks.exportBackup.mockResolvedValue(exportBackupResult());
    renderPage();

    fireEvent.click(screen.getByRole("button", { name: "Export backup" }));

    await waitFor(() =>
      expect(mocks.downloadBackup).toHaveBeenCalledWith(exportBackupResult()),
    );
    expect(await screen.findByText(/Saved fin-backup-2026-12-14\.json/)).toBeTruthy();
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

  it("rejects a file over ten mebibytes before reading it", async () => {
    renderPage();

    selectBackup(10 * 1024 * 1024 + 1);

    expect(await screen.findByText(/larger than 10 MiB/)).toBeTruthy();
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

