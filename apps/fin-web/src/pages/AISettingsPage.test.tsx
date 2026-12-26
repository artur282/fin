import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { AIProvider } from "../lib/types";

const mocks = vi.hoisted(() => ({
  aiStatus: vi.fn(),
  aiProviders: vi.fn(),
  createAIProvider: vi.fn(),
  updateAIProvider: vi.fn(),
  deleteAIProvider: vi.fn(),
  testAIProvider: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    aiStatus: mocks.aiStatus,
    aiProviders: mocks.aiProviders,
    createAIProvider: mocks.createAIProvider,
    updateAIProvider: mocks.updateAIProvider,
    deleteAIProvider: mocks.deleteAIProvider,
    testAIProvider: mocks.testAIProvider,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

import { AISettingsPage } from "./AISettingsPage";

const provider: AIProvider = {
  id: "provider-1",
  provider: "openai",
  model: "gpt-4o-mini",
  base_url: null,
  enabled: true,
  last_used_at: "2026-01-10T12:00:00Z",
  last_error: "quota exceeded",
  created_at: "2026-01-01T00:00:00Z",
  updated_at: "2026-01-01T00:00:00Z",
};

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <AISettingsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("AISettingsPage", () => {
  beforeEach(() => {
    mocks.aiStatus.mockReset();
    mocks.aiProviders.mockReset();
    mocks.createAIProvider.mockReset();
    mocks.updateAIProvider.mockReset();
    mocks.deleteAIProvider.mockReset();
    mocks.testAIProvider.mockReset();

    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.aiProviders.mockResolvedValue([provider]);
    mocks.deleteAIProvider.mockResolvedValue(undefined);
  });

  afterEach(() => {
    cleanup();
  });

  it("lists providers with their state and runs a test", async () => {
    mocks.testAIProvider.mockResolvedValue({
      provider: "openai",
      ok: false,
      message: "invalid API key",
    });
    renderPage();

    expect(await screen.findByText("gpt-4o-mini")).toBeTruthy();
    expect(screen.getAllByText("OpenAI").length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText("Enabled", { selector: "span" })).toBeTruthy();
    expect(screen.getByText(/Last used/)).toBeTruthy();
    expect(screen.getByText("Last error: quota exceeded")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "Test OpenAI" }));

    expect(await screen.findByText("invalid API key")).toBeTruthy();
    expect(mocks.testAIProvider.mock.calls[0]?.[0]).toBe(provider.id);
  });

  it("removes a provider after confirmation", async () => {
    vi.spyOn(window, "confirm").mockReturnValue(true);
    renderPage();

    await screen.findByText("gpt-4o-mini");
    fireEvent.click(screen.getByRole("button", { name: "Remove OpenAI" }));

    await waitFor(() =>
      expect(mocks.deleteAIProvider.mock.calls[0]?.[0]).toBe(provider.id),
    );
  });

  it("adds a provider and clears the API key from the form", async () => {
    mocks.aiProviders.mockResolvedValue([]);
    mocks.createAIProvider.mockResolvedValue({ ...provider, id: "provider-2" });
    renderPage();

    await screen.findByText("No AI providers configured");
    fireEvent.change(screen.getByLabelText("Provider"), { target: { value: "openai" } });
    fireEvent.change(screen.getByLabelText("Model"), { target: { value: "gpt-4o-mini" } });
    const keyField = screen.getByLabelText("API key") as HTMLInputElement;
    expect(keyField.type).toBe("password");
    fireEvent.change(keyField, { target: { value: "sk-secret-value" } });
    fireEvent.click(screen.getByRole("button", { name: "Add provider" }));

    await waitFor(() => {
      expect(mocks.createAIProvider.mock.calls[0]?.[0]).toEqual({
        provider: "openai",
        model: "gpt-4o-mini",
        api_key: "sk-secret-value",
        enabled: true,
      });
    });
    await waitFor(() => {
      expect((screen.getByLabelText("API key") as HTMLInputElement).value).toBe("");
    });
    expect(screen.queryByDisplayValue("sk-secret-value")).toBeNull();
    expect(document.body.textContent).not.toContain("sk-secret-value");
  });

  it("hints that receipt and scanned-PDF OCR need a vision-capable provider", async () => {
    renderPage();

    expect(
      await screen.findByText(/Receipt and scanned-PDF OCR require a vision-capable provider/),
    ).toBeTruthy();
  });

  it("disables real providers when the server has no master key", async () => {
    mocks.aiStatus.mockResolvedValue({ available: false, providers: 0, master_key: false });
    mocks.aiProviders.mockResolvedValue([]);
    renderPage();

    expect(await screen.findByText(/FIN_MASTER_KEY is not configured/)).toBeTruthy();
    const option = screen.getByRole("option", { name: "OpenAI" }) as HTMLOptionElement;
    expect(option.disabled).toBe(true);
  });

  it("defaults to OpenCode with an enabled API key field in local mode", async () => {
    mocks.aiStatus.mockResolvedValue({
      available: false,
      providers: 0,
      master_key: true,
      local: true,
    });
    mocks.aiProviders.mockResolvedValue([]);
    renderPage();

    expect(await screen.findByText(/Keys are stored in the OS keyring on this device/)).toBeTruthy();
    expect(await screen.findByText(/Ask runs on this device/)).toBeTruthy();
    expect((screen.getByLabelText("Provider") as HTMLSelectElement).value).toBe("opencode");
    expect((screen.getByLabelText("Model") as HTMLInputElement).value).toBe(
      "deepseek-v4.1-flash",
    );
    const keyField = screen.getByLabelText("API key") as HTMLInputElement;
    expect(keyField.disabled).toBe(false);
    expect(keyField.type).toBe("password");
    expect(screen.queryByText("Master key")).toBeNull();
    expect(screen.queryByText(/FIN_MASTER_KEY/)).toBeNull();

    fireEvent.change(screen.getByLabelText("Provider"), { target: { value: "openai" } });
    expect((screen.getByLabelText("Model") as HTMLInputElement).value).toBe("gpt-4.1-mini");
    expect((screen.getByLabelText("API key") as HTMLInputElement).disabled).toBe(false);
  });
});
