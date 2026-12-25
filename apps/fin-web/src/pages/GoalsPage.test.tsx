import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { Goal } from "../lib/types";

const mocks = vi.hoisted(() => ({
  goals: vi.fn(),
  accounts: vi.fn(),
  createGoal: vi.fn(),
  deleteGoal: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    goals: mocks.goals,
    accounts: mocks.accounts,
    createGoal: mocks.createGoal,
    deleteGoal: mocks.deleteGoal,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    status: "authenticated",
    mode: "server",
    user: {
      id: "user-1",
      email: "user@example.com",
      base_currency: "EUR",
      created_at: "2026-01-01T09:00:00Z",
    },
    profile: null,
  }),
}));

import { GoalsPage } from "./GoalsPage";

const goal: Goal = {
  id: "goal-1",
  name: "Emergency fund",
  target_minor: 600000,
  currency: "EUR",
  target_date: "2027-06-01",
  account_id: "account-1",
  progress_minor: 1500000,
  version: 1,
  created_at: "2026-01-01T09:00:00Z",
  updated_at: "2026-01-01T09:00:00Z",
};

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <GoalsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("GoalsPage", () => {
  afterEach(() => {
    cleanup();
  });

  beforeEach(() => {
    mocks.goals.mockResolvedValue([goal]);
    mocks.accounts.mockResolvedValue([
      {
        id: "account-1",
        name: "Savings",
        type: "savings",
        currency: "EUR",
        institution: null,
        opening_balance_minor: 0,
        balance_minor: 1500000,
        archived_at: null,
        version: 1,
        created_at: "2026-01-01T09:00:00Z",
        updated_at: "2026-01-01T09:00:00Z",
      },
    ]);
    mocks.createGoal.mockResolvedValue(goal);
    mocks.deleteGoal.mockResolvedValue(undefined);
  });

  it("caps the displayed fraction at the target and shows the linked balance", async () => {
    renderPage();

    expect(await screen.findByText("Completed.")).toBeTruthy();
    const card = screen.getByText("Emergency fund").closest("div");
    expect(card?.textContent).toContain("€6,000.00");
    expect(card?.textContent).toContain("of €6,000.00");
    expect(card?.textContent).toContain("Linked account balance: €15,000.00");
  });

  it("rejects a target date in the past before calling the API", async () => {
    renderPage();
    await screen.findByText("Emergency fund");

    fireEvent.change(screen.getByLabelText("Name"), { target: { value: "Trip" } });
    fireEvent.change(screen.getByLabelText("Target amount"), { target: { value: "500" } });
    fireEvent.change(screen.getByLabelText("Target date"), {
      target: { value: "2020-01-01" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Create goal" }));

    expect(await screen.findByText("Target date must not be in the past.")).toBeTruthy();
    await waitFor(() => expect(mocks.createGoal).not.toHaveBeenCalled());
  });
});

describe("GoalsPage API monthly metrics", () => {
  it("uses the API required amount on both lines and pluralizes one month", async () => {
    mocks.goals.mockResolvedValue([
      {
        ...goal,
        progress_minor: 300000,
        target_minor: 600000,
        required_monthly_minor: 45700,
        months_left: 1,
        priority: 10,
      },
    ]);
    mocks.accounts.mockResolvedValue([]);
    renderPage();

    expect(
      await screen.findByText(/Save €457\.00\/month to reach it by/),
    ).toBeTruthy();
    await waitFor(() =>
      expect(document.body.textContent).toContain(
        "Priority 10 · Required €457.00/month · 1 month left",
      ),
    );
    expect(document.body.textContent).not.toContain("228.50");
  });
});
