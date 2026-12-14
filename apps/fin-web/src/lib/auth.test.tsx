import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { NativeProfile } from "./native";

const mocks = vi.hoisted(() => ({
  nativeAvailable: vi.fn(() => true),
  nativeProfile: vi.fn(),
  nativeInit: vi.fn(),
  nativeUseServer: vi.fn(),
  restoreSession: vi.fn(),
  logout: vi.fn(),
  getAccessToken: vi.fn(),
  getApiBaseUrl: vi.fn(() => ""),
  setAccessToken: vi.fn(),
  subscribeSession: vi.fn<(listener: (token: string | null) => void) => () => void>(
    () => () => undefined,
  ),
  resetLocalMode: vi.fn(),
  setLocalFallback: vi.fn(),
  sessionListener: null as ((token: string | null) => void) | null,
}));

vi.mock("./native", () => ({
  nativeAvailable: mocks.nativeAvailable,
  nativeProfile: mocks.nativeProfile,
  nativeInit: mocks.nativeInit,
  nativeUseServer: mocks.nativeUseServer,
}));

vi.mock("./api", () => ({
  api: { restoreSession: mocks.restoreSession, logout: mocks.logout },
  getAccessToken: mocks.getAccessToken,
  getApiBaseUrl: mocks.getApiBaseUrl,
  setAccessToken: mocks.setAccessToken,
  subscribeSession: mocks.subscribeSession,
}));

vi.mock("./offline", () => ({
  resetLocalMode: mocks.resetLocalMode,
  setLocalFallback: mocks.setLocalFallback,
  localFallbackActive: () => false,
}));

import { AuthProvider, useAuth } from "./auth";

const localProfile: NativeProfile = {
  mode: "local",
  profileId: "0194f0a0-0000-7000-8000-0000000000cc",
  baseCurrency: "EUR",
  createdAt: "2026-12-14T09:00:00.000Z",
};

const serverProfile: NativeProfile = { ...localProfile, mode: "server", profileId: "server-1" };

const serverUser = {
  id: "user-1",
  email: "demo@example.com",
  base_currency: "EUR",
  created_at: "2026-01-01T00:00:00Z",
};

function Probe() {
  const auth = useAuth();
  return (
    <div>
      <p data-testid="state">{`${auth.status}|${auth.mode}|${auth.user?.email ?? "-"}`}</p>
      <button type="button" onClick={() => void auth.useOnDevice()}>
        use
      </button>
      <button type="button" onClick={() => void auth.signOut()}>
        sign out
      </button>
      <button type="button" onClick={() => void auth.signIn(serverUser)}>
        sign in
      </button>
      <button type="button" onClick={() => auth.applyProfile({ ...localProfile, baseCurrency: "USD" })}>
        currency
      </button>
    </div>
  );
}

function renderAuth() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <AuthProvider>
        <Probe />
      </AuthProvider>
    </QueryClientProvider>,
  );
}

async function state(): Promise<string> {
  const node = await screen.findByTestId("state");
  return node.textContent ?? "";
}

describe("auth session boot", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.nativeAvailable.mockReturnValue(true);
    mocks.sessionListener = null;
    mocks.subscribeSession.mockImplementation((listener: (token: string | null) => void) => {
      mocks.sessionListener = listener;
      return () => undefined;
    });
    mocks.getApiBaseUrl.mockReturnValue("");
  });

  afterEach(() => {
    cleanup();
  });

  it("keeps a plain browser on the login page", async () => {
    mocks.nativeAvailable.mockReturnValue(false);
    mocks.restoreSession.mockResolvedValue(null);

    renderAuth();
    await waitFor(async () => expect(await state()).toBe("anonymous|browser|-"));
    expect(mocks.restoreSession).toHaveBeenCalledTimes(1);
  });

  it("shows the welcome when a native install has no profile", async () => {
    mocks.nativeProfile.mockResolvedValue(null);

    renderAuth();
    await waitFor(async () => expect(await state()).toBe("unconfigured|browser|-"));
    expect(mocks.restoreSession).not.toHaveBeenCalled();
  });

  it("enters the app with a synthetic local user and no server session", async () => {
    mocks.nativeProfile.mockResolvedValue(localProfile);

    renderAuth();
    await waitFor(async () => expect(await state()).toBe("authenticated|local|On this device"));
    expect(mocks.restoreSession).not.toHaveBeenCalled();
  });

  it("restores a server session for a server profile", async () => {
    mocks.nativeProfile.mockResolvedValue(serverProfile);
    mocks.restoreSession.mockResolvedValue(serverUser);

    renderAuth();
    await waitFor(async () => expect(await state()).toBe("authenticated|server|demo@example.com"));
  });

  it("leaves the device copy for the login page when the user signs out", async () => {
    mocks.nativeProfile.mockResolvedValue(serverProfile);
    mocks.restoreSession.mockResolvedValue(null);

    renderAuth();
    await waitFor(async () => expect(await state()).toBe("authenticated|server|On this device"));

    fireEvent.click(screen.getByRole("button", { name: "sign out" }));
    await waitFor(async () => expect(await state()).toBe("anonymous|server|-"));
    expect(mocks.logout).not.toHaveBeenCalled();
    expect(mocks.setLocalFallback).toHaveBeenLastCalledWith(false);
  });

  it("opens the device copy when a server profile has no restorable session", async () => {
    mocks.nativeProfile.mockResolvedValue(serverProfile);
    mocks.restoreSession.mockResolvedValue(null);

    renderAuth();
    await waitFor(async () => expect(await state()).toBe("authenticated|server|On this device"));
    expect(mocks.setLocalFallback).toHaveBeenCalledWith(true);
    expect(mocks.restoreSession).toHaveBeenCalledTimes(1);
  });

  it("falls back to the device copy when a server token is cleared at runtime", async () => {
    mocks.nativeProfile.mockResolvedValue(serverProfile);
    mocks.restoreSession.mockResolvedValue(serverUser);

    renderAuth();
    await waitFor(async () => expect(await state()).toBe("authenticated|server|demo@example.com"));
    expect(mocks.setLocalFallback).toHaveBeenCalledWith(false);

    act(() => mocks.sessionListener?.(null));

    await waitFor(async () => expect(await state()).toBe("authenticated|server|On this device"));
    expect(mocks.setLocalFallback).toHaveBeenLastCalledWith(true);
    expect(mocks.nativeInit).not.toHaveBeenCalled();
  });

  it("clears the fallback when a server sign-in succeeds", async () => {
    mocks.nativeProfile.mockResolvedValue(serverProfile);
    mocks.restoreSession.mockResolvedValue(null);
    mocks.nativeUseServer.mockResolvedValue(serverProfile);
    mocks.getAccessToken.mockReturnValue("token-1");
    mocks.getApiBaseUrl.mockReturnValue("https://fin.example.test");

    renderAuth();
    await waitFor(async () => expect(await state()).toBe("authenticated|server|On this device"));
    expect(mocks.setLocalFallback).toHaveBeenLastCalledWith(true);

    fireEvent.click(screen.getByRole("button", { name: "sign in" }));
    await waitFor(async () => expect(await state()).toBe("authenticated|server|demo@example.com"));
    expect(mocks.setLocalFallback).toHaveBeenLastCalledWith(false);
  });

  it("creates the local profile from the welcome without a network call", async () => {
    mocks.nativeProfile.mockResolvedValue(null);
    mocks.nativeInit.mockResolvedValue(localProfile);
    renderAuth();
    await waitFor(async () => expect(await state()).toBe("unconfigured|browser|-"));

    fireEvent.click(screen.getByRole("button", { name: "use" }));
    await waitFor(async () => expect(await state()).toBe("authenticated|local|On this device"));
    expect(mocks.nativeInit).toHaveBeenCalledTimes(1);
    expect(mocks.restoreSession).not.toHaveBeenCalled();
  });

  it("signs out of a local profile without deleting data or calling the API", async () => {
    mocks.nativeProfile.mockResolvedValue(localProfile);
    renderAuth();
    await waitFor(async () => expect(await state()).toBe("authenticated|local|On this device"));

    fireEvent.click(screen.getByRole("button", { name: "sign out" }));
    await waitFor(async () => expect(await state()).toBe("unconfigured|local|-"));
    expect(mocks.logout).not.toHaveBeenCalled();
    expect(mocks.nativeInit).not.toHaveBeenCalled();
  });

  it("adopts the server snapshot when a first-run login succeeds", async () => {
    mocks.nativeProfile.mockResolvedValue(null);
    mocks.getAccessToken.mockReturnValue("token-1");
    mocks.getApiBaseUrl.mockReturnValue("https://fin.example.test");
    mocks.nativeUseServer.mockResolvedValue({ ...serverProfile });

    renderAuth();
    await waitFor(async () => expect(await state()).toBe("unconfigured|browser|-"));

    fireEvent.click(screen.getByRole("button", { name: "sign in" }));
    await waitFor(async () =>
      expect(await state()).toBe("authenticated|server|demo@example.com"),
    );
    expect(mocks.nativeUseServer).toHaveBeenCalledWith(
      "https://fin.example.test",
      "token-1",
    );
    expect(mocks.resetLocalMode).toHaveBeenCalled();
  });

  it("keeps the session when the bootstrap after login fails", async () => {
    mocks.nativeProfile.mockResolvedValue(null);
    mocks.getAccessToken.mockReturnValue("token-1");
    mocks.getApiBaseUrl.mockReturnValue("https://fin.example.test");
    mocks.nativeUseServer.mockRejectedValue("sync failed: connection refused");

    renderAuth();
    await waitFor(async () => expect(await state()).toBe("unconfigured|browser|-"));

    fireEvent.click(screen.getByRole("button", { name: "sign in" }));
    await waitFor(async () =>
      expect(await state()).toBe("authenticated|server|demo@example.com"),
    );
  });

  it("updates the synthetic user when the base currency changes", async () => {
    mocks.nativeProfile.mockResolvedValue(localProfile);
    renderAuth();
    await waitFor(async () => expect(await state()).toBe("authenticated|local|On this device"));

    fireEvent.click(screen.getByRole("button", { name: "currency" }));
    await waitFor(() => expect(mocks.resetLocalMode).toHaveBeenCalled());
  });
});