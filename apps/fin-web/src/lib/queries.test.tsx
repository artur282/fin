import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { renderHook, waitFor } from "@testing-library/react";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  fxRates: vi.fn(),
  monthlyReport: vi.fn(),
  forecast: vi.fn(),
}));

vi.mock("./api", () => ({
  api: {
    fxRates: mocks.fxRates,
    monthlyReport: mocks.monthlyReport,
    forecast: mocks.forecast,
  },
}));

import { queryKeys, useForecast, useFxRates, useMonthlyReport } from "./queries";

function wrapper({ children }: { children: ReactNode }) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return <QueryClientProvider client={client}>{children}</QueryClientProvider>;
}

describe("FX queries", () => {
  beforeEach(() => {
    mocks.fxRates.mockReset();
    mocks.monthlyReport.mockReset();
    mocks.forecast.mockReset();
  });

  it("keys reports and forecasts by currency and forwards it to the API", async () => {
    expect(queryKeys.monthlyReport("2026-12", "USD")).not.toEqual(
      queryKeys.monthlyReport("2026-12", "EUR"),
    );
    expect(queryKeys.forecastMonths(6, "USD")).not.toEqual(
      queryKeys.forecastMonths(6, "EUR"),
    );

    mocks.monthlyReport.mockResolvedValue({
      month: "2026-12",
      currency: "USD",
      income_minor: 0,
      expenses_minor: 0,
      net_minor: 0,
      top_categories: [],
      top_counterparties: [],
      subscriptions: { count: 0, monthly_minor: 0 },
      budget_variance: [],
      excluded_transactions: 0,
      note: "note",
      converted_transactions: 0,
      applied_rates: [],
    });
    mocks.forecast.mockResolvedValue({
      currency: "USD",
      method: "insufficient_history",
      based_on_months: 0,
      months: [],
      converted_transactions: 0,
      excluded_transactions: 0,
      applied_rates: [],
    });

    const reportHook = renderHook(() => useMonthlyReport("2026-12", "USD"), { wrapper });
    await waitFor(() => expect(reportHook.result.current.data?.currency).toBe("USD"));
    expect(mocks.monthlyReport).toHaveBeenCalledWith("2026-12", "USD");

    const forecastHook = renderHook(() => useForecast(6, "usd"), { wrapper });
    await waitFor(() => expect(forecastHook.result.current.data?.currency).toBe("USD"));
    expect(mocks.forecast).toHaveBeenCalledWith(6, "usd");
  });

  it("loads the FX rates list from the query hook", async () => {
    mocks.fxRates.mockResolvedValue([
      {
        id: "fx-1",
        from_currency: "USD",
        to_currency: "EUR",
        rate_date: "2026-12-01",
        rate_micros: 900_000,
        version: 1,
        created_at: "2026-12-01T00:00:00Z",
        updated_at: "2026-12-01T00:00:00Z",
      },
    ]);

    const { result } = renderHook(() => useFxRates(), { wrapper });

    await waitFor(() => expect(result.current.data).toHaveLength(1));
    expect(mocks.fxRates).toHaveBeenCalledTimes(1);
    expect(result.current.data?.[0]?.rate_micros).toBe(900_000);
  });
});
