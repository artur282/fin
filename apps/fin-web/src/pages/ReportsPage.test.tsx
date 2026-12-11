import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { MonthlyReport } from "../lib/types";

const mocks = vi.hoisted(() => ({
  monthlyReport: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    monthlyReport: mocks.monthlyReport,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

import { ReportsPage } from "./ReportsPage";

const report: MonthlyReport = {
  month: "2026-01",
  currency: "EUR",
  income_minor: 300000,
  expenses_minor: 120000,
  net_minor: 180000,
  top_categories: [
    { category_id: "cat-1", name: "Groceries", amount_minor: 45000 },
  ],
  top_counterparties: [
    { counterparty: "Supermarket", amount_minor: 45000 },
  ],
  subscriptions: { count: 2, monthly_minor: 2598 },
  budget_variance: [
    {
      budget_id: "budget-1",
      category_id: "cat-1",
      category_name: "Groceries",
      currency: "EUR",
      period: "month",
      window_start: "2026-01-01",
      window_end: "2026-01-31",
      amount_minor: 50000,
      spent_minor: 45000,
      remaining_minor: 5000,
      percent: 90,
      alert: "warning",
    },
  ],
  excluded_transactions: 3,
  note: "Only EUR transactions are included; FX conversion is not available.",
};

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <ReportsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("ReportsPage", () => {
  afterEach(() => {
    cleanup();
  });

  beforeEach(() => {
    mocks.monthlyReport.mockResolvedValue(report);
  });

  it("renders the real monthly report from the mocked API", async () => {
    renderPage();

    expect(await screen.findByText("€3,000.00")).toBeTruthy();
    expect(screen.getByText("€1,200.00")).toBeTruthy();
    expect(screen.getByText("€1,800.00")).toBeTruthy();
    expect(screen.getAllByText("Groceries").length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText("Supermarket")).toBeTruthy();
    expect(screen.getByText("Near limit")).toBeTruthy();
    expect(screen.getByText("90% used", { exact: false })).toBeTruthy();
    expect(
      screen.getByText("Only EUR transactions are included; FX conversion is not available."),
    ).toBeTruthy();
    expect(screen.getByText(/Excluded transactions: 3/)).toBeTruthy();
    expect(screen.getByText("2")).toBeTruthy();
  });

  it("shows an honest empty state when the month has no activity", async () => {
    mocks.monthlyReport.mockResolvedValue({
      ...report,
      income_minor: 0,
      expenses_minor: 0,
      net_minor: 0,
      top_categories: [],
      top_counterparties: [],
      budget_variance: [],
      excluded_transactions: 0,
      subscriptions: { count: 0, monthly_minor: 0 },
    });
    renderPage();

    expect(await screen.findByText("No transactions in January 2026")).toBeTruthy();
    expect(screen.getByText("No active subscriptions")).toBeTruthy();
    expect(screen.getByText("No budgets cover this month")).toBeTruthy();
  });
});
