import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { Subscription } from "../lib/types";

const mocks = vi.hoisted(() => ({
  mode: "server" as string,
  subscriptions: vi.fn(),
  detectSubscriptions: vi.fn(),
  createSubscription: vi.fn(),
  updateSubscription: vi.fn(),
  deleteSubscription: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    subscriptions: mocks.subscriptions,
    detectSubscriptions: mocks.detectSubscriptions,
    createSubscription: mocks.createSubscription,
    updateSubscription: mocks.updateSubscription,
    deleteSubscription: mocks.deleteSubscription,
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
    user: { id: "user-1", base_currency: "USD" },
    profile: null,
  }),
}));

import { SubscriptionsPage } from "./SubscriptionsPage";

const subscription: Subscription = {
  id: "0190f000-0000-7000-8000-000000000010",
  merchant: "Netflix",
  amount_minor: 1799,
  currency: "EUR",
  cadence: "monthly",
  next_renewal: "2026-12-20",
  status: "detected",
  confidence: 87,
  version: 1,
  created_at: "2026-01-01T00:00:00Z",
  updated_at: "2026-01-01T00:00:00Z",
};

const income: Subscription = {
  id: "0190f000-0000-7000-8000-000000000011",
  merchant: "Sueldo",
  amount_minor: 50000,
  currency: "USD",
  cadence: "monthly",
  next_renewal: "2027-01-01",
  status: "confirmed",
  confidence: 100,
  direction: "income",
  version: 1,
  created_at: "2026-12-28T00:00:00Z",
  updated_at: "2026-12-28T00:00:00Z",
};

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <SubscriptionsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("SubscriptionsPage", () => {
  beforeEach(() => {
    mocks.mode = "server";
    mocks.subscriptions.mockReset();
    mocks.detectSubscriptions.mockReset();
    mocks.createSubscription.mockReset();
    mocks.updateSubscription.mockReset();
    mocks.deleteSubscription.mockReset();
    mocks.subscriptions.mockResolvedValue([subscription]);
    mocks.detectSubscriptions.mockResolvedValue({ detected: 1, updated: 0, skipped: 2 });
    mocks.createSubscription.mockResolvedValue(income);
    mocks.updateSubscription.mockResolvedValue({ ...subscription, status: "confirmed" });
    mocks.deleteSubscription.mockResolvedValue(undefined);
  });

  afterEach(() => {
    cleanup();
  });

  it("renders real subscription data from the API", async () => {
    renderPage();

    expect(await screen.findByText("Netflix")).toBeTruthy();
    expect(screen.getByText(/Monthly ·/)).toBeTruthy();
    expect(screen.getAllByText(/€17\.99/).length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText(/€215\.88\/year/)).toBeTruthy();
    expect(screen.getByText(/Confidence 87%/)).toBeTruthy();
    expect(screen.getByText("Detected")).toBeTruthy();
    expect(screen.getByText("Recurring expense")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Confirm" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "Ignore" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "Cancel" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "Delete" })).toBeTruthy();
  });

  it("shows the detection summary after running detection", async () => {
    renderPage();

    await screen.findByText("Netflix");
    fireEvent.click(screen.getByRole("button", { name: "Detect subscriptions" }));

    expect(
      await screen.findByText(/Detected 1 new, updated 0, skipped 2\./),
    ).toBeTruthy();
    expect(mocks.detectSubscriptions).toHaveBeenCalledTimes(1);
  });

  it("shows an honest empty state and the API error message", async () => {
    mocks.subscriptions.mockRejectedValueOnce(new Error("subscriptions unavailable"));
    renderPage();

    expect(await screen.findByText("subscriptions unavailable")).toBeTruthy();
    expect(await screen.findByText("No recurring items yet")).toBeTruthy();
  });

  it("creates a recurring income item by hand in a local profile", async () => {
    mocks.mode = "local";
    mocks.subscriptions.mockResolvedValue([]);
    renderPage();

    expect(
      screen.getByText("Subscription detection is not available in a device-only profile yet."),
    ).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Detect subscriptions" })).toBeNull();

    fireEvent.change(screen.getByLabelText("Direction"), { target: { value: "income" } });
    fireEvent.change(screen.getByLabelText("Merchant or name"), { target: { value: "Sueldo" } });
    fireEvent.change(screen.getByLabelText("Amount"), { target: { value: "500" } });
    fireEvent.change(screen.getByLabelText("Currency"), { target: { value: "USD" } });
    fireEvent.change(screen.getByLabelText("Cadence"), { target: { value: "monthly" } });
    fireEvent.change(screen.getByLabelText("Next renewal"), { target: { value: "2027-01-01" } });
    fireEvent.click(screen.getByRole("button", { name: "Add recurring item" }));

    await waitFor(() =>
      expect(mocks.createSubscription).toHaveBeenCalledWith({
        merchant: "Sueldo",
        amount_minor: 50000,
        currency: "USD",
        cadence: "monthly",
        next_renewal: "2027-01-01",
        status: "confirmed",
        confidence: 100,
        direction: "income",
      }),
    );
    expect(await screen.findByText('Saved recurring income "Sueldo".')).toBeTruthy();
  });

  it("shows the direction of each recurring item and edits it", async () => {
    mocks.subscriptions.mockResolvedValue([
      income,
      { ...subscription, id: "sub-2", confidence: 80 },
    ]);
    renderPage();

    expect(await screen.findByText("Recurring income")).toBeTruthy();
    expect(screen.getByText("Recurring expense")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Detect subscriptions" })).toBeTruthy();

    const editButtons = await screen.findAllByRole("button", { name: "Edit" });
    fireEvent.click(editButtons[1] as HTMLElement);
    expect((screen.getByLabelText("Merchant or name") as HTMLInputElement).value).toBe("Netflix");
    fireEvent.change(screen.getByLabelText("Amount"), { target: { value: "20" } });
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

    await waitFor(() =>
      expect(mocks.updateSubscription).toHaveBeenCalledWith("sub-2", {
        merchant: "Netflix",
        amount_minor: 2000,
        currency: "EUR",
        cadence: "monthly",
        next_renewal: "2026-12-20",
        status: "confirmed",
        confidence: 100,
        direction: "expense",
      }),
    );
  });
});
