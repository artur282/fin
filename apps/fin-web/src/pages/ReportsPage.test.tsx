import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { MonthlyReport } from "../lib/types";

const mocks = vi.hoisted(() => ({
  monthlyReport: vi.fn(),
  anomalies: vi.fn(),
  aiSummary: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    monthlyReport: mocks.monthlyReport,
    anomalies: mocks.anomalies,
    aiSummary: mocks.aiSummary,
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

import { currentMonthIso } from "../lib/reports";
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
      converted_transactions: 0,
      excluded_transactions: 0,
      applied_rates: [],
    },
  ],
  excluded_transactions: 3,
  note: "Only EUR transactions are included; FX conversion is not available.",
  converted_transactions: 0,
  applied_rates: [],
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

  it("shows the empty anomalies message once", async () => {
    renderPage();
    expect(await screen.findAllByText("No anomalies detected.")).toHaveLength(1);
  });

  beforeEach(() => {
    mocks.monthlyReport.mockResolvedValue(report);
    mocks.anomalies.mockResolvedValue({
      anomalies: [],
      summary: "No anomalies detected.",
      ai_summary: null,
      generated_at: "2026-01-15T00:00:00Z",
    });
    mocks.aiSummary.mockResolvedValue({
      month: "2026-01",
      currency: "EUR",
      narrative: "Mock narrative summary.",
      key_points: ["Income was 3000.00 EUR."],
      generated_by: "deterministic",
      provider: null,
      model: null,
      usage: null,
    });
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

  it("uses the base currency by default and passes a selected currency to the query", async () => {
    renderPage();

    await screen.findByText("€3,000.00");
    expect(mocks.monthlyReport).toHaveBeenCalledWith(currentMonthIso(), "EUR");

    fireEvent.change(screen.getByLabelText("Currency"), { target: { value: "usd" } });
    await waitFor(() =>
      expect(mocks.monthlyReport).toHaveBeenCalledWith(currentMonthIso(), "USD"),
    );
  });

  it("shows honest conversion counts and the applied rates summary", async () => {
    mocks.monthlyReport.mockResolvedValue({
      ...report,
      converted_transactions: 2,
      excluded_transactions: 1,
      applied_rates: [
        {
          from_currency: "USD",
          to_currency: "EUR",
          rate_date: "2026-12-01",
          rate_micros: 900_000,
          reciprocal: false,
        },
        {
          from_currency: "EUR",
          to_currency: "GBP",
          rate_date: "2026-12-01",
          rate_micros: 1_250_000,
          reciprocal: true,
        },
      ],
      note: "Converted 2 transactions to EUR using FX rates; 1 transactions in other currencies are excluded because no FX rate applies.",
    });
    renderPage();

    expect(await screen.findByText("Converted transactions: 2")).toBeTruthy();
    expect(screen.getByText("Excluded transactions: 1")).toBeTruthy();
    expect(screen.getByText("Applied FX rates")).toBeTruthy();
    expect(screen.getByText("USD → EUR at 0.9 on 2026-12-01")).toBeTruthy();
    expect(
      screen.getByText("EUR → GBP at 1.25 on 2026-12-01 (reciprocal)"),
    ).toBeTruthy();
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

  it("shows an inline error for an invalid currency instead of querying a fallback", async () => {
    renderPage();
    await waitFor(() =>
      expect(mocks.monthlyReport).toHaveBeenCalledWith(currentMonthIso(), "EUR"),
    );
    mocks.monthlyReport.mockClear();

    fireEvent.change(screen.getByLabelText("Currency"), { target: { value: "XX" } });

    expect(
      await screen.findByText("Currency must be a 3-10 character uppercase code"),
    ).toBeTruthy();
    expect(
      (screen.getByRole("button", { name: "Generate summary" }) as HTMLButtonElement)
        .disabled,
    ).toBe(true);
    await new Promise((resolve) => setTimeout(resolve, 25));
    expect(mocks.monthlyReport).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText("Currency"), { target: { value: "USD" } });
    await waitFor(() =>
      expect(mocks.monthlyReport).toHaveBeenCalledWith(currentMonthIso(), "USD"),
    );
    expect(
      screen.queryByText("Currency must be a 3-10 character uppercase code"),
    ).toBeNull();
  });

  it("requests and renders the monthly summary", async () => {
    renderPage();
    await screen.findByText("€3,000.00");
    fireEvent.click(screen.getByRole("button", { name: "Generate summary" }));
    expect(await screen.findByText("Mock narrative summary.")).toBeTruthy();
    expect(screen.getByText("Income was 3000.00 EUR.")).toBeTruthy();
    expect(mocks.aiSummary).toHaveBeenCalledWith({
      month: currentMonthIso(),
      currency: "EUR",
    });
  });

  it("explains anomalies with AI on demand and shows errors gracefully", async () => {
    const anomalyList = {
      anomalies: [
        {
          id: "anomaly-1",
          type: "duplicate",
          severity: "warning",
          title: "Possible duplicate",
          detail: "Two identical -EUR 12.99 charges on 2026-01-10.",
          transaction_ids: ["t-1", "t-2"],
          subscription_id: null,
          amount_minor: -1299,
          currency: "EUR",
          date: "2026-01-10",
        },
      ],
      summary: "1 anomaly detected.",
      ai_summary: null,
      generated_at: "2026-01-15T00:00:00Z",
    };
    mocks.anomalies.mockImplementation((explain: boolean) =>
      Promise.resolve(
        explain
          ? { ...anomalyList, ai_summary: "Likely a duplicate charge at the same shop." }
          : anomalyList,
      ),
    );
    renderPage();

    expect(await screen.findByText("Possible duplicate")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Explain with AI" }));
    expect(
      await screen.findByText("Likely a duplicate charge at the same shop."),
    ).toBeTruthy();
    expect(mocks.anomalies).toHaveBeenCalledWith(true);
    // The deterministic list stays visible after explaining.
    expect(screen.getByText("Possible duplicate")).toBeTruthy();

    cleanup();
    mocks.anomalies.mockImplementation((explain: boolean) =>
      explain
        ? Promise.reject(new Error("no AI provider is configured"))
        : Promise.resolve(anomalyList),
    );
    renderPage();
    expect(await screen.findByText("Possible duplicate")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Explain with AI" }));
    expect(await screen.findByText("no AI provider is configured")).toBeTruthy();
    expect(screen.getByText("Possible duplicate")).toBeTruthy();
  });
});
