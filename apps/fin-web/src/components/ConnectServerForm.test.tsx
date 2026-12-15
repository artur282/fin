import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { NativeProfile } from "../lib/native";

const mocks = vi.hoisted(() => ({
  completeServerConnect: vi.fn(),
  configureApiBaseUrl: vi.fn(),
  setAccessToken: vi.fn(),
  resetLocalMode: vi.fn(),
  nativeLogin: vi.fn(),
  nativeServerEmpty: vi.fn(),
  nativeUpload: vi.fn(),
  nativeUseServer: vi.fn(),
  nativeExportBackup: vi.fn(),
  downloadBackup: vi.fn(),
  calls: [] as string[],
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({ completeServerConnect: mocks.completeServerConnect }),
}));

vi.mock("../lib/native", () => ({
  downloadBackup: mocks.downloadBackup,
  nativeExportBackup: mocks.nativeExportBackup,
  nativeLogin: mocks.nativeLogin,
  nativeServerEmpty: mocks.nativeServerEmpty,
  nativeUpload: mocks.nativeUpload,
  nativeUseServer: mocks.nativeUseServer,
  nativeErrorMessage: (error: unknown) => String(error),
}));

vi.mock("../lib/api", () => ({
  configureApiBaseUrl: mocks.configureApiBaseUrl,
  setAccessToken: mocks.setAccessToken,
}));

vi.mock("../lib/offline", () => ({ resetLocalMode: mocks.resetLocalMode }));

import { ConnectServerForm, USE_SERVER_DATA_CONFIRMATION } from "./ConnectServerForm";

const user = {
  id: "user-1",
  email: "demo@example.com",
  base_currency: "EUR",
  created_at: "2026-01-01T00:00:00Z",
};

const login = {
  user,
  tokens: {
    access_token: "access-1",
    refresh_token: "refresh-1",
    token_type: "bearer",
    expires_in: 900,
  },
  credentialsPersisted: true,
  credentialsNotice: null,
};

const serverProfile: NativeProfile = {
  mode: "server",
  profileId: "profile-1",
  baseCurrency: "EUR",
  createdAt: "2026-12-14T09:00:00.000Z",
};

function fillForm() {
  fireEvent.change(screen.getByLabelText("API URL"), {
    target: { value: "https://fin.example.test" },
  });
  fireEvent.change(screen.getByLabelText("Email"), {
    target: { value: "demo@example.com" },
  });
  fireEvent.change(screen.getByLabelText("Password"), {
    target: { value: "secret" },
  });
}

describe("ConnectServerForm", () => {
  beforeEach(() => {
    mocks.calls.length = 0;
    mocks.nativeLogin.mockReset().mockImplementation(async () => {
      mocks.calls.push("login");
      return login;
    });
    mocks.nativeServerEmpty.mockReset().mockImplementation(async () => {
      mocks.calls.push("empty");
      return true;
    });
    mocks.nativeUpload.mockReset().mockImplementation(async () => {
      mocks.calls.push("upload");
      return { bootstrapped: true, pushed: 8, pulled: 0, conflicts: 0 };
    });
    mocks.nativeUseServer.mockReset().mockImplementation(async () => {
      mocks.calls.push("use_server");
      return serverProfile;
    });
    mocks.nativeExportBackup.mockReset();
    mocks.downloadBackup.mockReset();
    mocks.completeServerConnect.mockReset();
    mocks.configureApiBaseUrl.mockReset();
    mocks.setAccessToken.mockReset();
    mocks.resetLocalMode.mockReset();
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  it("uploads the local outbox before switching to server mode", async () => {
    render(<ConnectServerForm />);
    fillForm();

    fireEvent.click(screen.getByRole("button", { name: "Connect" }));

    await waitFor(() => expect(mocks.completeServerConnect).toHaveBeenCalledTimes(1));
    expect(mocks.calls).toEqual(["login", "empty", "upload", "use_server"]);
    expect(mocks.nativeUpload).toHaveBeenCalledWith("https://fin.example.test", "access-1");
    expect(mocks.nativeUseServer).toHaveBeenCalledWith(
      "https://fin.example.test",
      "access-1",
    );
    expect(mocks.configureApiBaseUrl).toHaveBeenCalledWith("https://fin.example.test");
    expect(mocks.setAccessToken).toHaveBeenCalledWith("access-1");
    expect(mocks.completeServerConnect).toHaveBeenCalledWith(user, serverProfile);
    expect(mocks.resetLocalMode).toHaveBeenCalled();
  });

  it("never uploads into a server that already has data", async () => {
    mocks.nativeServerEmpty.mockImplementation(async () => {
      mocks.calls.push("empty");
      return false;
    });
    render(<ConnectServerForm />);
    fillForm();

    fireEvent.click(screen.getByRole("button", { name: "Connect" }));

    expect(await screen.findByTestId("server-has-data")).toBeTruthy();
    expect(mocks.calls).toEqual(["login", "empty"]);
    expect(mocks.nativeUpload).not.toHaveBeenCalled();
    expect(mocks.nativeUseServer).not.toHaveBeenCalled();
    expect(screen.getByRole("button", { name: "Use server data" })).toBeTruthy();
  });

  it("cancels the destructive path without changing anything", async () => {
    mocks.nativeServerEmpty.mockResolvedValue(false);
    render(<ConnectServerForm />);
    fillForm();
    fireEvent.click(screen.getByRole("button", { name: "Connect" }));
    await screen.findByTestId("server-has-data");

    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.getByRole("button", { name: "Connect" })).toBeTruthy();
    expect(mocks.nativeUseServer).not.toHaveBeenCalled();
  });

  it("needs the explicit confirmation before replacing the local ledger", async () => {
    mocks.nativeServerEmpty.mockResolvedValue(false);
    render(<ConnectServerForm />);
    fillForm();
    fireEvent.click(screen.getByRole("button", { name: "Connect" }));
    await screen.findByTestId("server-has-data");

    const confirm = vi.spyOn(window, "confirm").mockReturnValue(false);
    fireEvent.click(screen.getByRole("button", { name: "Use server data" }));
    expect(confirm).toHaveBeenCalledWith(USE_SERVER_DATA_CONFIRMATION);
    expect(mocks.nativeUseServer).not.toHaveBeenCalled();

    confirm.mockReturnValue(true);
    fireEvent.click(screen.getByRole("button", { name: "Use server data" }));
    await waitFor(() => expect(mocks.completeServerConnect).toHaveBeenCalledTimes(1));
    expect(mocks.nativeUseServer).toHaveBeenCalledWith(
      "https://fin.example.test",
      "access-1",
    );
    expect(mocks.nativeUpload).not.toHaveBeenCalled();
  });

  it("offers a local backup before the destructive server replacement", async () => {
    mocks.nativeServerEmpty.mockResolvedValue(false);
    const exported = {
      fileName: "fin-backup-2026-12-14.json",
      document: { app: "fin", kind: "fin-local-backup", schema_version: 1 },
    };
    mocks.nativeExportBackup.mockResolvedValue(exported);
    render(<ConnectServerForm />);
    fillForm();
    fireEvent.click(screen.getByRole("button", { name: "Connect" }));
    await screen.findByTestId("server-has-data");

    fireEvent.click(screen.getByRole("button", { name: "Export backup" }));

    await waitFor(() => expect(mocks.nativeExportBackup).toHaveBeenCalledTimes(1));
    expect(mocks.downloadBackup).toHaveBeenCalledWith(exported);
    expect(
      await screen.findByText(
        "Download started for fin-backup-2026-12-14.json. Check your browser downloads to confirm the file was saved.",
      ),
    ).toBeTruthy();
    expect(screen.queryByText(/^Saved /)).toBeNull();
    expect(mocks.nativeUseServer).not.toHaveBeenCalled();
    expect(mocks.completeServerConnect).not.toHaveBeenCalled();
    expect(screen.getByRole("button", { name: "Use server data" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "Cancel" })).toBeTruthy();
  });

  it("shows the typed error when the pre-replacement backup fails", async () => {
    mocks.nativeServerEmpty.mockResolvedValue(false);
    mocks.nativeExportBackup.mockRejectedValue(
      "local backup is available only for a local profile",
    );
    render(<ConnectServerForm />);
    fillForm();
    fireEvent.click(screen.getByRole("button", { name: "Connect" }));
    await screen.findByTestId("server-has-data");

    fireEvent.click(screen.getByRole("button", { name: "Export backup" }));

    expect(
      await screen.findByText("local backup is available only for a local profile"),
    ).toBeTruthy();
    expect(mocks.downloadBackup).not.toHaveBeenCalled();
    expect(screen.queryByText(/Download started for/)).toBeNull();
    expect(screen.getByRole("button", { name: "Use server data" })).toBeTruthy();
  });

  it("passes the memory-only keyring notice to the connected session", async () => {
    const notice =
      "Server credentials could not be saved in the OS keyring; this session stays in memory until you sign out or restart.";
    mocks.nativeLogin.mockImplementation(async () => {
      mocks.calls.push("login");
      return { ...login, credentialsPersisted: false, credentialsNotice: notice };
    });
    render(<ConnectServerForm />);
    fillForm();

    fireEvent.click(screen.getByRole("button", { name: "Connect" }));

    await waitFor(() => expect(mocks.completeServerConnect).toHaveBeenCalledTimes(1));
    expect(mocks.completeServerConnect).toHaveBeenCalledWith(user, serverProfile, notice);
    expect(screen.getByText(/OS keyring/)).toBeTruthy();
  });

  it("keeps the local profile and shows the error when connecting fails", async () => {
    mocks.nativeLogin.mockRejectedValue("connect failed: invalid email or password");
    render(<ConnectServerForm />);
    fillForm();

    fireEvent.click(screen.getByRole("button", { name: "Connect" }));

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "connect failed: invalid email or password",
    );
    expect(mocks.nativeUpload).not.toHaveBeenCalled();
    expect(mocks.nativeUseServer).not.toHaveBeenCalled();
    expect(mocks.completeServerConnect).not.toHaveBeenCalled();
  });

  it("asks for all three fields before any network work", async () => {
    render(<ConnectServerForm />);
    fireEvent.click(screen.getByRole("button", { name: "Connect" }));

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Enter the API URL, email and password.",
    );
    expect(mocks.nativeLogin).not.toHaveBeenCalled();
  });
});