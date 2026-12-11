import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { Subscription } from "../lib/types";

const mocks = vi.hoisted(() => ({
  subscriptions: vi.fn(),
  detectSubscriptions: vi.fn(),
  updateSubscription: vi.fn(),
  deleteSubscription: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    subscriptions: mocks.subscriptions,
    detectSubscriptions: mocks.detectSubscriptions,
    updateSubscription: mocks.updateSubscription,
    deleteSubscription: mocks.deleteSubscription,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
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
    mocks.subscriptions.mockResolvedValue([subscription]);
    mocks.detectSubscriptions.mockResolvedValue({ detected: 1, updated: 0, skipped: 2 });
    mocks.updateSubscription.mockResolvedValue({ ...subscription, status: "confirmed" });
    mocks.deleteSubscription.mockResolvedValue(undefined);
  });

  afterEach(() => {
    cleanup();
  });

  it("renders real subscription data from the API", async () => {
    renderPage();

    expect(await screen.findByText("Netflix")).toBeTruthy();
    expect(screen.getByText(/Monthly/)).toBeTruthy();
    expect(screen.getAllByText(/€17\.99/).length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText(/€215\.88\/year/)).toBeTruthy();
    expect(screen.getByText(/Confidence 87%/)).toBeTruthy();
    expect(screen.getByText("Detected")).toBeTruthy();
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
    expect(await screen.findByText("No subscriptions detected")).toBeTruthy();
  });
});
