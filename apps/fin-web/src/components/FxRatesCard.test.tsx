import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { Account, FxRate } from "../lib/types";

const mocks = vi.hoisted(() => ({
  fxRates: vi.fn(),
  createFxRate: vi.fn(),
  updateFxRate: vi.fn(),
  deleteFxRate: vi.fn(),
  accounts: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    fxRates: mocks.fxRates,
    createFxRate: mocks.createFxRate,
    updateFxRate: mocks.updateFxRate,
    deleteFxRate: mocks.deleteFxRate,
    accounts: mocks.accounts,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

import { FxRatesCard } from "./FxRatesCard";

function account(currency: string): Account {
  return {
    id: `acc-${currency}`,
    name: `${currency} account`,
    type: "checking",
    currency,
    institution: null,
    opening_balance_minor: 0,
    archived_at: null,
    version: 1,
    created_at: "2026-01-01T00:00:00Z",
    updated_at: "2026-01-01T00:00:00Z",
  };
}

function rate(overrides: Partial<FxRate> = {}): FxRate {
  return {
    id: "fx-1",
    from_currency: "EUR",
    to_currency: "USD",
    rate_date: "2026-12-26",
    rate_micros: 1_000_000,
    source: "manual",
    version: 1,
    created_at: "2026-12-26T00:00:00Z",
    updated_at: "2026-12-26T00:00:00Z",
    ...overrides,
  };
}

function quoteResponse(base: string, rates: Record<string, number>): Response {
  return new Response(
    JSON.stringify({
      result: "success",
      base_code: base,
      time_last_update_utc: "Sat, 26 Dec 2026 00:02:31 +0000",
      rates,
    }),
    { status: 200, headers: { "content-type": "application/json" } },
  );
}

function renderCard(baseCurrency = "EUR") {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <FxRatesCard baseCurrency={baseCurrency} />
    </QueryClientProvider>,
  );
}

function field(label: string): HTMLInputElement {
  return screen.getByLabelText(label) as HTMLInputElement;
}

describe("FxRatesCard online rates", () => {
  beforeEach(() => {
    mocks.fxRates.mockReset();
    mocks.createFxRate.mockReset();
    mocks.updateFxRate.mockReset();
    mocks.deleteFxRate.mockReset();
    mocks.accounts.mockReset();
    mocks.fxRates.mockResolvedValue([]);
    mocks.accounts.mockResolvedValue([]);
    mocks.createFxRate.mockImplementation(async (input) => rate({ id: `created-${input.to_currency}`, ...input }));
    mocks.updateFxRate.mockImplementation(async (id, patch) => rate({ id, ...patch }));
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => quoteResponse("EUR", { USD: 1.08, VES: 300.5 })),
    );
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("fetches one pair into the form without saving it", async () => {
    renderCard("EUR");
    await screen.findByText("No FX rates yet");

    fireEvent.change(field("From currency"), { target: { value: "eur" } });
    fireEvent.change(field("To currency"), { target: { value: "usd" } });
    fireEvent.click(screen.getByRole("button", { name: "Fetch online rate" }));

    await waitFor(() => expect(field("Rate").value).toBe("1.08"));
    expect(field("From currency").value).toBe("EUR");
    expect(field("To currency").value).toBe("USD");
    expect(field("Rate date").value).toBe("2026-12-26");
    expect(field("Source").value).toBe("open.er-api.com");
    expect(
      await screen.findByText("Online rate EUR → USD loaded for 2026-12-26."),
    ).toBeTruthy();
    expect(fetch).toHaveBeenCalledWith(
      "https://open.er-api.com/v6/latest/EUR",
      expect.objectContaining({ method: "GET" }),
    );
    expect(mocks.createFxRate).not.toHaveBeenCalled();
  });

  it("shows an error when the online service cannot be reached", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => {
        throw new TypeError("offline");
      }),
    );
    renderCard("EUR");
    await screen.findByText("No FX rates yet");

    fireEvent.change(field("From currency"), { target: { value: "EUR" } });
    fireEvent.change(field("To currency"), { target: { value: "USD" } });
    fireEvent.click(screen.getByRole("button", { name: "Fetch online rate" }));

    expect(
      await screen.findByText(
        "Could not reach the online rate service. Check your connection and try again.",
      ),
    ).toBeTruthy();
    expect(mocks.createFxRate).not.toHaveBeenCalled();
  });

  it("updates online rates for every currency found in accounts and rates", async () => {
    mocks.accounts.mockResolvedValue([account("USD"), account("VES")]);
    renderCard("EUR");
    await screen.findByText("No FX rates yet");

    fireEvent.click(screen.getByRole("button", { name: "Update online rates" }));

    await waitFor(() => expect(mocks.createFxRate).toHaveBeenCalledTimes(2));
    expect(mocks.createFxRate.mock.calls.map(([input]) => input)).toEqual([
      {
        from_currency: "EUR",
        to_currency: "USD",
        rate_date: "2026-12-26",
        rate_micros: 1_080_000,
        source: "open.er-api.com",
      },
      {
        from_currency: "EUR",
        to_currency: "VES",
        rate_date: "2026-12-26",
        rate_micros: 300_500_000,
        source: "open.er-api.com",
      },
    ]);
    expect(
      await screen.findByText(
        "Online rates for EUR (2026-12-26): 2 created, 0 updated, 0 skipped.",
      ),
    ).toBeTruthy();
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it("updates an existing pair/date and skips currencies the provider lacks", async () => {
    mocks.fxRates.mockResolvedValue([rate()]);
    mocks.accounts.mockResolvedValue([account("USD"), account("VES")]);
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => quoteResponse("EUR", { USD: 1.08 })),
    );
    renderCard("EUR");
    await screen.findByText(/Effective 2026-12-26/);

    fireEvent.click(screen.getByRole("button", { name: "Update online rates" }));

    await waitFor(() =>
      expect(mocks.updateFxRate).toHaveBeenCalledWith("fx-1", {
        rate_micros: 1_080_000,
        source: "open.er-api.com",
      }),
    );
    expect(mocks.createFxRate).not.toHaveBeenCalled();
    expect(
      await screen.findByText(
        "Online rates for EUR (2026-12-26): 0 created, 1 updated, 1 skipped.",
      ),
    ).toBeTruthy();
  });

  it("requires a default currency for the bulk update", async () => {
    renderCard("");
    await screen.findByText("No FX rates yet");

    fireEvent.click(screen.getByRole("button", { name: "Update online rates" }));

    expect(
      await screen.findByText("Set a default currency before updating online rates."),
    ).toBeTruthy();
    expect(fetch).not.toHaveBeenCalled();
  });
});
