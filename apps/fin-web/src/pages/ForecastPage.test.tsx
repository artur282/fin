import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { ForecastResponse } from "../lib/types";

const mocks = vi.hoisted(() => ({
  forecast: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    forecast: mocks.forecast,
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

import { ForecastPage } from "./ForecastPage";

const insufficient: ForecastResponse = {
  currency: "EUR",
  method: "insufficient_history",
  based_on_months: 0,
  months: [
    {
      month: "2026-12",
      expected_income_minor: 0,
      expected_expenses_minor: 0,
      expected_net_minor: 0,
      lower_minor: 0,
      upper_minor: 0,
      renewals: [],
    },
  ],
  converted_transactions: 0,
  excluded_transactions: 0,
  applied_rates: [],
};

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <ForecastPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("ForecastPage", () => {
  beforeEach(() => {
    mocks.forecast.mockResolvedValue(insufficient);
  });

  afterEach(() => {
    cleanup();
  });

  it("renders a clear table instead of inventing data with insufficient history", async () => {
    renderPage();

    expect(await screen.findByText("Not enough history to forecast")).toBeTruthy();
    expect(screen.getByText(/Method: insufficient history/)).toBeTruthy();
    expect(screen.getByText("No known renewals")).toBeTruthy();
    expect(screen.getByText("December 2026")).toBeTruthy();
    expect(screen.getAllByText("€0.00").length).toBeGreaterThanOrEqual(3);
  });

  it("uses the base currency by default and passes a selected currency to the query", async () => {
    renderPage();

    await screen.findByText("Not enough history to forecast");
    expect(mocks.forecast).toHaveBeenCalledWith(6, "EUR");

    fireEvent.change(screen.getByLabelText("Currency"), { target: { value: "usd" } });
    await waitFor(() => expect(mocks.forecast).toHaveBeenCalledWith(6, "USD"));
  });

  it("shows an inline error for an invalid currency instead of querying a fallback", async () => {
    renderPage();
    await waitFor(() => expect(mocks.forecast).toHaveBeenCalledWith(6, "EUR"));
    mocks.forecast.mockClear();

    fireEvent.change(screen.getByLabelText("Currency"), { target: { value: "XX" } });

    expect(
      await screen.findByText("Currency must be a 3-10 character uppercase code"),
    ).toBeTruthy();
    await new Promise((resolve) => setTimeout(resolve, 25));
    expect(mocks.forecast).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText("Currency"), { target: { value: "USD" } });
    await waitFor(() => expect(mocks.forecast).toHaveBeenCalledWith(6, "USD"));
    expect(
      screen.queryByText("Currency must be a 3-10 character uppercase code"),
    ).toBeNull();
  });

  it("shows conversion metadata and applied rates honestly", async () => {
    mocks.forecast.mockResolvedValue({
      ...insufficient,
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
      ],
    });
    renderPage();

    expect(await screen.findByText("Converted transactions: 2")).toBeTruthy();
    expect(screen.getByText("Excluded transactions: 1")).toBeTruthy();
    expect(screen.getByText("Applied FX rates")).toBeTruthy();
    expect(screen.getByText("USD → EUR at 0.9 on 2026-12-01")).toBeTruthy();
  });
});
