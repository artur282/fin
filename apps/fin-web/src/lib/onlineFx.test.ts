import { describe, expect, it } from "vitest";

import {
  ONLINE_FX_MALFORMED_ERROR,
  ONLINE_FX_NETWORK_ERROR,
  ONLINE_FX_SOURCE,
  ONLINE_FX_UNAVAILABLE_ERROR,
  OnlineFxError,
  fetchOnlineFxRates,
  onlineRateInput,
  onlineRateMicros,
  parseOnlineFxResponse,
} from "./onlineFx";

function payload(overrides: Record<string, unknown> = {}) {
  return {
    result: "success",
    base_code: "EUR",
    time_last_update_utc: "Sat, 26 Dec 2026 00:02:31 +0000",
    rates: { USD: 1.083456, VES: 300.5, JPY: 170.1234567 },
    ...overrides,
  };
}

describe("parseOnlineFxResponse", () => {
  it("maps the provider payload to integer micros and the UTC date", () => {
    const quote = parseOnlineFxResponse(payload(), "eur", new Date("2026-01-01T00:00:00Z"));
    expect(quote.base).toBe("EUR");
    expect(quote.source).toBe(ONLINE_FX_SOURCE);
    expect(quote.rateDate).toBe("2026-12-26");
    expect(quote.ratesMicros.USD).toBe(1_083_456);
    expect(quote.ratesMicros.VES).toBe(300_500_000);
    expect(quote.ratesMicros.JPY).toBe(170_123_457);
  });

  it("skips invalid rates and falls back to today when the date is unusable", () => {
    const quote = parseOnlineFxResponse(
      payload({
        time_last_update_utc: "not a date",
        rates: { USD: 1.2, BAD: -1, ZERO: 0, TEXT: "x", TINY: 0.0000001 },
      }),
      "EUR",
      new Date("2026-12-26T12:00:00Z"),
    );
    expect(quote.rateDate).toBe("2026-12-26");
    expect(quote.ratesMicros).toEqual({ USD: 1_200_000 });
  });

  it("rejects an unsupported or mismatched payload", () => {
    expect(() =>
      parseOnlineFxResponse(payload({ result: "error", "error-type": "unsupported-code" }), "EUR"),
    ).toThrow("No online rates are available for EUR (unsupported-code).");
    expect(() => parseOnlineFxResponse(payload({ base_code: "USD" }), "EUR")).toThrow(
      ONLINE_FX_MALFORMED_ERROR,
    );
    expect(() => parseOnlineFxResponse({ result: "success", base_code: "EUR" }, "EUR")).toThrow(
      ONLINE_FX_MALFORMED_ERROR,
    );
    expect(() => parseOnlineFxResponse(payload({ rates: {} }), "EUR")).toThrow(
      ONLINE_FX_MALFORMED_ERROR,
    );
    expect(() => parseOnlineFxResponse(payload(), "eur!")) .toThrow(OnlineFxError);
  });

  it("returns one pair's rate and rejects the same or missing currency", () => {
    const quote = parseOnlineFxResponse(payload(), "EUR");
    expect(onlineRateMicros(quote, "usd")).toBe(1_083_456);
    expect(onlineRateInput(quote, "USD")).toBe("1.083456");
    expect(() => onlineRateMicros(quote, "EUR")).toThrow(
      "From and to currencies must differ.",
    );
    expect(() => onlineRateMicros(quote, "GBP")).toThrow(
      "No online rate is available for EUR → GBP.",
    );
  });
});

describe("fetchOnlineFxRates", () => {
  it("requests the encoded base in uppercase and parses the response", async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    const fetchImpl = (async (url: string | URL | Request, init?: RequestInit) => {
      calls.push({ url: String(url), init });
      return new Response(JSON.stringify(payload()), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    }) as typeof fetch;

    const quote = await fetchOnlineFxRates(" eur ", fetchImpl);
    expect(calls).toHaveLength(1);
    expect(calls[0]?.url).toBe("https://open.er-api.com/v6/latest/EUR");
    expect(calls[0]?.init?.method).toBe("GET");
    expect(quote.ratesMicros.USD).toBe(1_083_456);
  });

  it("maps network, 404, unavailable and malformed responses to typed errors", async () => {
    await expect(
      fetchOnlineFxRates("EUR", (async () => {
        throw new TypeError("offline");
      }) as typeof fetch),
    ).rejects.toThrow(ONLINE_FX_NETWORK_ERROR);

    await expect(
      fetchOnlineFxRates("EUR", (async () => new Response("not found", { status: 404 })) as typeof fetch),
    ).rejects.toThrow("No online rates are available for EUR.");

    await expect(
      fetchOnlineFxRates("EUR", (async () => new Response("down", { status: 503 })) as typeof fetch),
    ).rejects.toThrow(ONLINE_FX_UNAVAILABLE_ERROR);

    await expect(
      fetchOnlineFxRates(
        "EUR",
        (async () => new Response("<html>", { status: 200 })) as typeof fetch,
      ),
    ).rejects.toThrow(ONLINE_FX_MALFORMED_ERROR);

    await expect(fetchOnlineFxRates("not-a-code", (async () => new Response("{}")) as typeof fetch))
      .rejects.toThrow("Currency must be a 3-10 character uppercase code.");
  });
});
