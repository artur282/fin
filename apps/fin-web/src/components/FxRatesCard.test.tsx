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

describe("FxRatesCard", () => {
  beforeEach(() => {
    mocks.fxRates.mockReset();
    mocks.createFxRate.mockReset();
    mocks.updateFxRate.mockReset();
    mocks.deleteFxRate.mockReset();
    mocks.accounts.mockReset();
    mocks.fxRates.mockResolvedValue([]);
    mocks.accounts.mockResolvedValue([]);
    mocks.createFxRate.mockImplementation(async (input) =>
      rate({ id: `created-${input.to_currency}`, ...input }),
    );
    mocks.updateFxRate.mockImplementation(async (id, patch) => rate({ id, ...patch }));
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => quoteResponse("EUR", { USD: 1.08, VES: 300.5 })),
    );
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("shows the default currency, currencies in use and readable grouped rates", async () => {
    mocks.fxRates.mockResolvedValue([
      rate({ id: "new", from_currency: "EUR", to_currency: "USD", rate_micros: 1_080_000 }),
      rate({
        id: "old",
        from_currency: "EUR",
        to_currency: "USD",
        rate_date: "2026-12-01",
        rate_micros: 1_050_000,
      }),
      rate({
        id: "ves",
        from_currency: "EUR",
        to_currency: "VES",
        rate_micros: 300_500_000,
        source: "open.er-api.com",
      }),
    ]);
    mocks.accounts.mockResolvedValue([account("EUR"), account("USD"), account("VES")]);

    renderCard("EUR");

    expect(screen.getByText("Default currency: EUR")).toBeTruthy();
    expect(await screen.findByText("1 EUR = 1.08 USD")).toBeTruthy();
    expect(screen.getByText("1 EUR = 300.5 VES")).toBeTruthy();
    expect(screen.getByText("Other currencies in use: USD, VES")).toBeTruthy();
    expect(screen.getByText(/Dec 26, 2026 · manual/)).toBeTruthy();
    expect(screen.getByText(/Dec 26, 2026 · open\.er-api\.com/)).toBeTruthy();
    expect(screen.getByText("1 earlier rate")).toBeTruthy();
    expect(screen.getByText("1 EUR = 1.05 USD")).toBeTruthy();
    expect(screen.queryByText(/micros/i)).toBeNull();
  });

  it("updates online rates for every currency in use and names the saved currencies", async () => {
    mocks.accounts.mockResolvedValue([account("USD"), account("VES")]);
    renderCard("EUR");
    await screen.findByText("No FX rates yet");

    expect(screen.getByText("Other currencies in use: USD, VES")).toBeTruthy();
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
      await screen.findByText("Updated online rates for EUR (2026-12-26): USD, VES."),
    ).toBeTruthy();
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(fetch).toHaveBeenCalledWith(
      "https://open.er-api.com/v6/latest/EUR",
      expect.objectContaining({ method: "GET" }),
    );
  });

  it("updates an existing pair/date and reports currencies without an online rate", async () => {
    mocks.fxRates.mockResolvedValue([
      rate({ id: "fx-1", rate_date: "2026-12-26", rate_micros: 1_000_000 }),
    ]);
    mocks.accounts.mockResolvedValue([account("USD"), account("VES")]);
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => quoteResponse("EUR", { USD: 1.08 })),
    );
    renderCard("EUR");
    await screen.findByText("1 EUR = 1 USD");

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
        "Updated online rates for EUR (2026-12-26): USD. No online rate for VES.",
      ),
    ).toBeTruthy();
  });

  it("says online rates are already up to date when the quote matches", async () => {
    mocks.fxRates.mockResolvedValue([
      rate({ id: "fx-1", rate_micros: 1_080_000, source: "open.er-api.com" }),
    ]);
    mocks.accounts.mockResolvedValue([account("USD")]);
    renderCard("EUR");
    await screen.findByText("1 EUR = 1.08 USD");

    fireEvent.click(screen.getByRole("button", { name: "Update online rates" }));

    expect(
      await screen.findByText("Online rates are already up to date."),
    ).toBeTruthy();
    expect(mocks.createFxRate).not.toHaveBeenCalled();
    expect(mocks.updateFxRate).not.toHaveBeenCalled();
  });

  it("fills one pair from the online service without saving it", async () => {
    renderCard("EUR");
    await screen.findByText("No FX rates yet");

    expect(field("From currency").value).toBe("EUR");
    fireEvent.change(field("To currency"), { target: { value: "usd" } });
    fireEvent.click(screen.getByRole("button", { name: "Fetch online rate" }));

    await waitFor(() => expect(field("Rate").value).toBe("1.08"));
    expect(field("From currency").value).toBe("EUR");
    expect(field("To currency").value).toBe("USD");
    expect(field("Date").value).toBe("2026-12-26");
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

    fireEvent.change(field("To currency"), { target: { value: "USD" } });
    fireEvent.click(screen.getByRole("button", { name: "Fetch online rate" }));

    expect(
      await screen.findByText(
        "Could not reach the online rate service. Check your connection and try again.",
      ),
    ).toBeTruthy();
    expect(mocks.createFxRate).not.toHaveBeenCalled();
  });

  it("adds a manual rate anchored to the default currency and previews the conversion", async () => {
    renderCard("EUR");
    await screen.findByText("No FX rates yet");

    expect(screen.getByText("No other currencies in use.")).toBeTruthy();
    fireEvent.change(field("To currency"), { target: { value: "usd" } });
    fireEvent.change(field("Rate"), { target: { value: "1.08" } });

    expect(screen.getByText("1 EUR = 1.08 USD")).toBeTruthy();

    fireEvent.change(field("Date"), { target: { value: "2026-12-02" } });
    fireEvent.change(field("Source"), { target: { value: "BCV" } });
    fireEvent.click(screen.getByRole("button", { name: "Add FX rate" }));

    await waitFor(() =>
      expect(mocks.createFxRate).toHaveBeenCalledWith({
        from_currency: "EUR",
        to_currency: "USD",
        rate_date: "2026-12-02",
        rate_micros: 1_080_000,
        source: "BCV",
      }),
    );
    expect(await screen.findByText("FX rate added.")).toBeTruthy();
    expect(field("To currency").value).toBe("");
    expect(field("Rate").value).toBe("");
  });

  it("rejects invalid manual input with clear errors and calls nothing", async () => {
    renderCard("EUR");
    await screen.findByText("No FX rates yet");

    fireEvent.change(field("To currency"), { target: { value: "USD" } });
    fireEvent.change(field("Rate"), { target: { value: "1.1234567" } });
    fireEvent.click(screen.getByRole("button", { name: "Add FX rate" }));
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Rate must be a positive decimal with at most 6 decimal places",
    );
    expect(mocks.createFxRate).not.toHaveBeenCalled();

    fireEvent.change(field("From currency"), { target: { value: "USD" } });
    fireEvent.change(field("To currency"), { target: { value: "usd" } });
    fireEvent.change(field("Rate"), { target: { value: "1" } });
    fireEvent.click(screen.getByRole("button", { name: "Add FX rate" }));
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "From and to currencies must differ.",
    );
    expect(mocks.createFxRate).not.toHaveBeenCalled();
  });

  it("deletes a rate after a confirmation naming the rate and date", async () => {
    mocks.fxRates.mockResolvedValue([rate({ rate_micros: 900_000, rate_date: "2026-12-01" })]);
    const confirm = vi.spyOn(window, "confirm").mockReturnValue(true);
    renderCard("EUR");
    await screen.findByText("1 EUR = 0.9 USD");

    fireEvent.click(
      screen.getByRole("button", { name: "Delete FX rate EUR/USD 2026-12-01" }),
    );

    expect(confirm).toHaveBeenCalledWith(
      "Delete the rate 1 EUR = 0.9 USD for Dec 1, 2026?",
    );
    await waitFor(() => expect(mocks.deleteFxRate).toHaveBeenCalledWith("fx-1"));
    expect(await screen.findByText("FX rate deleted.")).toBeTruthy();
  });

  it("does not delete when the confirmation is declined", async () => {
    mocks.fxRates.mockResolvedValue([rate({ rate_date: "2026-12-01" })]);
    const confirm = vi.spyOn(window, "confirm").mockReturnValue(false);
    renderCard("EUR");
    await screen.findByText("1 EUR = 1 USD");

    fireEvent.click(
      screen.getByRole("button", { name: "Delete FX rate EUR/USD 2026-12-01" }),
    );

    expect(confirm).toHaveBeenCalled();
    expect(mocks.deleteFxRate).not.toHaveBeenCalled();
  });

  it("asks for a default currency before using FX rates", async () => {
    renderCard("");
    await screen.findByText("Set a default currency first to use FX rates.");

    expect(screen.queryByRole("button", { name: "Update online rates" })).toBeNull();
    expect(screen.queryByText("Add a rate manually")).toBeNull();
  });
});
