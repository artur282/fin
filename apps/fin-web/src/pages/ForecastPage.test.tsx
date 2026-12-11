import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen } from "@testing-library/react";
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
});
