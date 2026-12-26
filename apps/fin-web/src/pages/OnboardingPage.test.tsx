import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { AIProvider, User } from "../lib/types";

const mocks = vi.hoisted(() => ({
  mode: "server" as "browser" | "local" | "server",
  user: null as User | null,
  profile: null as {
    mode: "local" | "server";
    profileId: string;
    baseCurrency: string;
    createdAt: string;
  } | null,
  updateUser: vi.fn(),
  applyProfile: vi.fn(),
  signOut: vi.fn(async () => undefined),
  updateMe: vi.fn(),
  aiProviders: vi.fn(),
  createAIProvider: vi.fn(),
  accounts: vi.fn(),
  createAccount: vi.fn(),
  setBaseCurrency: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    updateMe: mocks.updateMe,
    aiProviders: mocks.aiProviders,
    createAIProvider: mocks.createAIProvider,
    accounts: mocks.accounts,
    createAccount: mocks.createAccount,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    mode: mocks.mode,
    user: mocks.user,
    profile: mocks.profile,
    applyProfile: mocks.applyProfile,
    signOut: mocks.signOut,
    updateUser: mocks.updateUser,
  }),
}));

vi.mock("../lib/native", () => ({
  nativeErrorMessage: (error: unknown) => String(error),
  nativeSetBaseCurrency: mocks.setBaseCurrency,
}));

import { OnboardingPage } from "./OnboardingPage";

const baseUser: User = {
  id: "user-1",
  email: "new@example.com",
  base_currency: "EUR",
  preferred_language: "en",
  onboarding_completed: false,
  created_at: "2026-12-25T10:00:00Z",
};

const savedProvider: AIProvider = {
  id: "provider-1",
  provider: "opencode",
  model: "deepseek-v4.1-flash",
  base_url: null,
  enabled: true,
  last_used_at: null,
  last_error: null,
  created_at: "2026-12-25T10:00:00Z",
  updated_at: "2026-12-25T10:00:00Z",
};

const createdAccount = {
  id: "account-1",
  name: "Banco",
  type: "checking",
  currency: "USD",
  institution: null,
  opening_balance_minor: 15050,
  archived_at: null,
  version: 1,
  created_at: "2026-12-25T10:00:00Z",
  updated_at: "2026-12-25T10:00:00Z",
};

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={["/onboarding"]}>
        <Routes>
          <Route path="/onboarding" element={<OnboardingPage />} />
          <Route path="/" element={<p>Dashboard home</p>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("OnboardingPage", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    localStorage.clear();
    mocks.mode = "server";
    mocks.profile = null;
    mocks.user = { ...baseUser };
    mocks.updateMe.mockImplementation(async (patch: Partial<User>) => ({
      ...baseUser,
      ...patch,
    }));
    mocks.aiProviders.mockResolvedValue([]);
    mocks.createAIProvider.mockResolvedValue(savedProvider);
    mocks.accounts.mockResolvedValue([]);
    mocks.createAccount.mockResolvedValue(createdAccount);
    mocks.setBaseCurrency.mockResolvedValue({
      mode: "local",
      profileId: "profile-local-1",
      baseCurrency: "USD",
      createdAt: "2026-12-25T10:00:00Z",
    });
  });

  afterEach(() => {
    cleanup();
    localStorage.clear();
  });

  it("walks a new server account through language, currency, AI key and first account", async () => {
    renderPage();

    expect(await screen.findByText("Let's set up your ledger.")).toBeTruthy();
    expect(screen.getByText("Step 1 of 5")).toBeTruthy();

    fireEvent.change(screen.getByLabelText("Language"), { target: { value: "es" } });
    expect(screen.getByText("Preparemos tu libro de finanzas.")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Idioma"), { target: { value: "en" } });

    fireEvent.click(screen.getByRole("button", { name: "Get started" }));
    await waitFor(() =>
      expect(mocks.updateMe).toHaveBeenCalledWith({ preferred_language: "en" }),
    );
    expect(await screen.findByText("Choose your default currency")).toBeTruthy();

    fireEvent.change(screen.getByLabelText("Default currency"), {
      target: { value: "usd" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save and continue" }));
    await waitFor(() =>
      expect(mocks.updateMe).toHaveBeenCalledWith({ base_currency: "USD" }),
    );
    expect(await screen.findByText("Connect your AI provider")).toBeTruthy();

    const model = (await screen.findByLabelText("Model")) as HTMLInputElement;
    expect(model.value).toBe("deepseek-v4.1-flash");
    const key = screen.getByLabelText("API key") as HTMLInputElement;
    expect(key.type).toBe("password");
    fireEvent.change(key, { target: { value: "oc_secret_key" } });
    fireEvent.click(screen.getByRole("button", { name: "Save and continue" }));

    await waitFor(() =>
      expect(mocks.createAIProvider).toHaveBeenCalledWith({
        provider: "opencode",
        model: "deepseek-v4.1-flash",
        enabled: true,
        api_key: "oc_secret_key",
      }),
    );
    expect(await screen.findByText("Add your first account")).toBeTruthy();

    fireEvent.change(await screen.findByLabelText("Account name"), {
      target: { value: "Banco" },
    });
    expect((screen.getByLabelText("Currency") as HTMLInputElement).value).toBe("USD");
    fireEvent.change(screen.getByLabelText("Opening balance"), {
      target: { value: "150.50" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Create account and continue" }));

    await waitFor(() =>
      expect(mocks.createAccount).toHaveBeenCalledWith({
        name: "Banco",
        type: "checking",
        currency: "USD",
        opening_balance_minor: 15050,
      }),
    );
    expect(await screen.findByText("You're ready to use Fin")).toBeTruthy();
    expect(screen.getByText("English")).toBeTruthy();
    expect(screen.getByText("Configured")).toBeTruthy();
    expect(screen.getByText("Banco created")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "Finish setup" }));
    await waitFor(() =>
      expect(mocks.updateMe).toHaveBeenCalledWith({
        onboarding_completed: true,
        preferred_language: "en",
        base_currency: "USD",
      }),
    );
    expect(mocks.updateUser).toHaveBeenCalledWith(
      expect.objectContaining({ onboarding_completed: true }),
    );
    expect(await screen.findByText("Dashboard home")).toBeTruthy();
  });

  it("validates the AI key and allows skipping AI and the first account", async () => {
    renderPage();

    fireEvent.click(await screen.findByRole("button", { name: "Get started" }));
    await screen.findByText("Choose your default currency");
    fireEvent.click(screen.getByRole("button", { name: "Save and continue" }));
    expect(await screen.findByText("Connect your AI provider")).toBeTruthy();

    fireEvent.click(await screen.findByRole("button", { name: "Save and continue" }));
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "API key is required for this provider.",
    );
    expect(mocks.createAIProvider).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole("button", { name: "Skip for now" }));
    expect(await screen.findByText("Add your first account")).toBeTruthy();
    fireEvent.click(
      await screen.findByRole("button", { name: "Create account and continue" }),
    );
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Enter an account name.",
    );
    fireEvent.click(screen.getByRole("button", { name: "Skip for now" }));

    expect(await screen.findByText("You're ready to use Fin")).toBeTruthy();
    expect(screen.getAllByText("Skipped")).toHaveLength(2);
    fireEvent.click(screen.getByRole("button", { name: "Finish setup" }));
    await waitFor(() =>
      expect(mocks.updateMe).toHaveBeenCalledWith({
        onboarding_completed: true,
        preferred_language: "en",
        base_currency: "EUR",
      }),
    );
  });

  it("shows existing providers and accounts and continues without creating duplicates", async () => {
    mocks.aiProviders.mockResolvedValue([savedProvider]);
    mocks.accounts.mockResolvedValue([createdAccount]);
    renderPage();

    fireEvent.click(await screen.findByRole("button", { name: "Get started" }));
    await screen.findByText("Choose your default currency");
    fireEvent.click(screen.getByRole("button", { name: "Save and continue" }));

    expect(await screen.findByText("AI is already configured")).toBeTruthy();
    expect(screen.getByText("OpenCode")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));

    expect(await screen.findByText("Your ledger already has accounts")).toBeTruthy();
    expect(screen.getByText("Banco", { selector: "span" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));

    expect(await screen.findByText("You're ready to use Fin")).toBeTruthy();
    expect(screen.getByText("Already configured")).toBeTruthy();
    expect(screen.getByText("1 account ready")).toBeTruthy();
  });

  it("lets the user skip the whole tour from the first step", async () => {
    renderPage();

    fireEvent.click(await screen.findByRole("button", { name: "Skip tour" }));
    await waitFor(() =>
      expect(mocks.updateMe).toHaveBeenCalledWith({
        onboarding_completed: true,
        preferred_language: "en",
      }),
    );
    expect(await screen.findByText("Dashboard home")).toBeTruthy();
  });

  it("keeps API errors visible and stays on the step", async () => {
    mocks.createAIProvider.mockRejectedValue(new Error("FIN_MASTER_KEY is not configured"));
    renderPage();

    fireEvent.click(await screen.findByRole("button", { name: "Get started" }));
    await screen.findByText("Choose your default currency");
    fireEvent.click(screen.getByRole("button", { name: "Save and continue" }));

    await screen.findByLabelText("API key");
    fireEvent.change(screen.getByLabelText("API key"), { target: { value: "oc_key" } });
    fireEvent.click(screen.getByRole("button", { name: "Save and continue" }));

    expect(await screen.findByText("FIN_MASTER_KEY is not configured")).toBeTruthy();
    expect(screen.getByText("Connect your AI provider")).toBeTruthy();
  });

  it("runs the local-device flow with localStorage state and local AI setup", async () => {
    mocks.mode = "local";
    mocks.user = {
      ...baseUser,
      id: "profile-local-1",
      email: "On this device",
    };
    mocks.profile = {
      mode: "local",
      profileId: "profile-local-1",
      baseCurrency: "EUR",
      createdAt: "2026-12-25T10:00:00Z",
    };
    renderPage();

    fireEvent.click(await screen.findByRole("button", { name: "Get started" }));
    expect(await screen.findByText("Choose your default currency")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Default currency"), {
      target: { value: "USD" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save and continue" }));

    await waitFor(() => expect(mocks.setBaseCurrency).toHaveBeenCalledWith("USD"));
    expect(mocks.applyProfile).toHaveBeenCalledWith(mocks.profile === null ? null : {
      ...mocks.profile,
      baseCurrency: "USD",
    });
    expect(await screen.findByText("Connect your AI provider")).toBeTruthy();
    expect(mocks.aiProviders).toHaveBeenCalled();
    expect(screen.queryByText("AI needs a server connection")).toBeNull();
    const model = (await screen.findByLabelText("Model")) as HTMLInputElement;
    expect(model.value).toBe("deepseek-v4.1-flash");
    fireEvent.change(screen.getByLabelText("API key"), {
      target: { value: "oc_local_key" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save and continue" }));
    await waitFor(() =>
      expect(mocks.createAIProvider).toHaveBeenCalledWith({
        provider: "opencode",
        model: "deepseek-v4.1-flash",
        enabled: true,
        api_key: "oc_local_key",
      }),
    );

    expect(await screen.findByText("Starter account ready")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));

    expect(await screen.findByText("You're ready to use Fin")).toBeTruthy();
    expect(screen.getByText("Configured")).toBeTruthy();
    expect(screen.getByText("Starter Cash account ready")).toBeTruthy();
    expect(screen.queryByText("Needs a server connection")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Finish setup" }));

    await waitFor(() =>
      expect(mocks.updateUser).toHaveBeenCalledWith(
        expect.objectContaining({
          onboarding_completed: true,
          base_currency: "USD",
        }),
      ),
    );
    expect(mocks.updateMe).not.toHaveBeenCalled();
    expect(JSON.parse(localStorage.getItem("fin:onboarding:profile-local-1") ?? "{}")).toEqual({
      completed: true,
      language: "en",
    });
    expect(await screen.findByText("Dashboard home")).toBeTruthy();
  });
});
