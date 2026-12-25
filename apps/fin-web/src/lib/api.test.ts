import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import {
  ApiError,
  api,
  configureApiBaseUrl,
  getAccessToken,
  refreshAccessToken,
  setAccessToken,
  subscribeSession,
} from "./api";
import type { Account, AuthResponse, TokenPair, User } from "./types";

const user: User = {
  id: "0190f000-0000-7000-8000-000000000001",
  email: "demo@example.com",
  base_currency: "EUR",
  created_at: "2026-01-01T00:00:00Z",
};

const tokens: TokenPair = {
  access_token: "access-token-1",
  refresh_token: "refresh-token-1",
  token_type: "bearer",
  expires_in: 900,
};

const authResponse: AuthResponse = { user, tokens };

const account: Account = {
  id: "0190f000-0000-7000-8000-000000000002",
  name: "Everyday",
  type: "checking",
  currency: "EUR",
  institution: "Bank",
  opening_balance_minor: 10000,
  archived_at: null,
  version: 1,
  created_at: "2026-01-01T00:00:00Z",
  updated_at: "2026-01-01T00:00:00Z",
};

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function errorResponse(
  status: number,
  code: string,
  message: string,
  requestId: string | null = null,
): Response {
  return jsonResponse(
    { error: { code, message, details: {}, request_id: requestId } },
    status,
  );
}

function initOf(call: unknown[]): RequestInit {
  return (call[1] ?? {}) as RequestInit;
}

function headerOf(init: RequestInit, name: string): string | null {
  return new Headers(init.headers).get(name);
}

describe("api client", () => {
  beforeEach(() => {
    setAccessToken(null);
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("logs in, keeps the access token in memory and sends device metadata", async () => {
    const fetchMock = vi.fn(async () => jsonResponse(authResponse));
    vi.stubGlobal("fetch", fetchMock);

    const result = await api.login({ email: "demo@example.com", password: "secret" });
    expect(result.user.email).toBe("demo@example.com");

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("/v1/auth/login");
    expect(init.credentials).toBe("include");
    const body = JSON.parse(String(init.body)) as Record<string, unknown>;
    expect(body).toMatchObject({
      email: "demo@example.com",
      password: "secret",
      platform: "web",
      device_name: "Web browser",
    });

    fetchMock.mockResolvedValueOnce(jsonResponse([account]));
    await api.accounts();
    const accountsInit = initOf(fetchMock.mock.calls[1] as unknown[]);
    expect(headerOf(accountsInit, "Authorization")).toBe("Bearer access-token-1");

    expect(localStorage.length).toBe(0);
    expect(localStorage.getItem("access_token")).toBeNull();
    expect(localStorage.getItem("refresh_token")).toBeNull();
  });

  it("points the session at a connected server and restores the default", async () => {
    const fetchMock = vi.fn(async () => jsonResponse([account]));
    vi.stubGlobal("fetch", fetchMock);

    try {
      configureApiBaseUrl("https://fin.example.test/");
      await api.accounts();
      const [connectedUrl] = fetchMock.mock.calls[0] as unknown as [string];
      expect(connectedUrl).toBe(
        "https://fin.example.test/v1/accounts?include_archived=true",
      );
    } finally {
      configureApiBaseUrl(null);
    }

    await api.accounts();
    const [defaultUrl] = fetchMock.mock.calls[1] as unknown as [string];
    expect(defaultUrl).toBe("/v1/accounts?include_archived=true");
  });

  it("refreshes once on a 401 and retries the original request", async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(errorResponse(401, "unauthorized", "access token expired"))
      .mockResolvedValueOnce(jsonResponse(tokens))
      .mockResolvedValueOnce(jsonResponse([account]));
    vi.stubGlobal("fetch", fetchMock);
    setAccessToken("stale-token");

    const accounts = await api.accounts();
    expect(accounts).toHaveLength(1);
    expect(fetchMock).toHaveBeenCalledTimes(3);

    const [refreshUrl, refreshInit] = fetchMock.mock.calls[1] as unknown as [string, RequestInit];
    expect(refreshUrl).toBe("/v1/auth/refresh");
    expect(refreshInit.method).toBe("POST");
    expect(refreshInit.body).toBeUndefined();
    expect(refreshInit.credentials).toBe("include");

    const retriedInit = initOf(fetchMock.mock.calls[2] as unknown[]);
    expect(headerOf(retriedInit, "Authorization")).toBe("Bearer access-token-1");
  });

  it("clears the session when the refresh fails and never retries twice", async () => {
    const listener = vi.fn();
    const unsubscribe = subscribeSession(listener);

    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(errorResponse(401, "unauthorized", "access token expired"))
      .mockResolvedValueOnce(errorResponse(401, "unauthorized", "refresh token revoked"));
    vi.stubGlobal("fetch", fetchMock);
    setAccessToken("stale-token");
    listener.mockClear();

    await expect(api.accounts()).rejects.toBeInstanceOf(ApiError);
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(listener).toHaveBeenCalledWith(null);

    fetchMock.mockResolvedValueOnce(jsonResponse([account]));
    await api.accounts();
    const afterInit = initOf(fetchMock.mock.calls[2] as unknown[]);
    expect(headerOf(afterInit, "Authorization")).toBeNull();
    unsubscribe();
  });

  it("does not refresh when the 401 has a different error code", async () => {
    const fetchMock = vi.fn(async () =>
      errorResponse(401, "invalid_token", "token is not valid", "req-42"),
    );
    vi.stubGlobal("fetch", fetchMock);
    setAccessToken("stale-token");

    await expect(api.accounts()).rejects.toMatchObject({
      status: 401,
      code: "invalid_token",
      requestId: "req-42",
    });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("surfaces server errors verbatim, including closed registration", async () => {
    const fetchMock = vi.fn(async () =>
      errorResponse(403, "forbidden", "registration is closed on this instance"),
    );
    vi.stubGlobal("fetch", fetchMock);

    await expect(
      api.register({ email: "new@example.com", password: "password123", base_currency: "EUR" }),
    ).rejects.toThrow("registration is closed on this instance");
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("treats a register response without tokens as an unauthenticated account", async () => {
    const fetchMock = vi.fn(async () => jsonResponse(user, 201));
    vi.stubGlobal("fetch", fetchMock);

    await expect(
      api.register({ email: "new@example.com", password: "password123", base_currency: "EUR" }),
    ).resolves.toEqual({ user, authenticated: false });
    expect(getAccessToken()).toBeNull();
  });

  it("updates profile preferences and onboarding state with PATCH /v1/me", async () => {
    const updated = {
      ...user,
      preferred_language: "es",
      base_currency: "USD",
      onboarding_completed: true,
    };
    const fetchMock = vi.fn(async () => jsonResponse(updated));
    vi.stubGlobal("fetch", fetchMock);
    setAccessToken("token-1");

    await expect(
      api.updateMe({
        preferred_language: "es",
        base_currency: "USD",
        onboarding_completed: true,
      }),
    ).resolves.toEqual(updated);

    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("/v1/me");
    expect(init.method).toBe("PATCH");
    expect(headerOf(init, "Authorization")).toBe("Bearer token-1");
    expect(JSON.parse(String(init.body))).toEqual({
      preferred_language: "es",
      base_currency: "USD",
      onboarding_completed: true,
    });
  });

  it("calls the password reset and email verification endpoints", async () => {
    const forgotMessage = "if the email is registered, a password reset link has been sent";
    const resendMessage =
      "if the account exists and is unverified, a verification link has been sent";
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const path = String(input);
      if (path === "/v1/auth/password/forgot") {
        return jsonResponse({ message: forgotMessage }, 202);
      }
      if (path === "/v1/auth/password/reset") {
        return new Response(null, { status: 204 });
      }
      if (path === "/v1/auth/email/verify") {
        return new Response(null, { status: 204 });
      }
      if (path === "/v1/auth/email/resend") {
        return jsonResponse({ message: resendMessage }, 202);
      }
      throw new Error("unexpected request " + path);
    });
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.forgotPassword({ email: "user@example.com" })).resolves.toEqual({
      message: forgotMessage,
    });
    await expect(
      api.resetPassword({ token: "reset-token", new_password: "a new password" }),
    ).resolves.toBeUndefined();
    await expect(api.verifyEmail({ token: "verify-token" })).resolves.toBeUndefined();
    await expect(api.resendVerificationEmail({ email: "user@example.com" })).resolves.toEqual({
      message: resendMessage,
    });

    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map(([url]) => url)).toEqual([
      "/v1/auth/password/forgot",
      "/v1/auth/password/reset",
      "/v1/auth/email/verify",
      "/v1/auth/email/resend",
    ]);
    expect(calls.map(([, init]) => init.method)).toEqual(["POST", "POST", "POST", "POST"]);
    expect(calls.map(([, init]) => JSON.parse(String(init.body)))).toEqual([
      { email: "user@example.com" },
      { token: "reset-token", new_password: "a new password" },
      { token: "verify-token" },
      { email: "user@example.com" },
    ]);
    expect(calls.every(([, init]) => headerOf(init, "Authorization") === null)).toBe(true);
  });

  it("does not refresh the session when a public auth endpoint returns 401", async () => {
    const fetchMock = vi.fn(async () =>
      errorResponse(401, "unauthorized", "access token expired"),
    );
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.forgotPassword({ email: "user@example.com" })).rejects.toMatchObject({
      status: 401,
      code: "unauthorized",
    });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("keeps typed invalid-token errors for reset and verify", async () => {
    const fetchMock = vi.fn(async () =>
      errorResponse(400, "invalid_input", "invalid or expired token", "req-token"),
    );
    vi.stubGlobal("fetch", fetchMock);

    await expect(
      api.resetPassword({ token: "bad", new_password: "a new password" }),
    ).rejects.toMatchObject({
      status: 400,
      code: "invalid_input",
      message: "invalid or expired token",
      requestId: "req-token",
    });
    await expect(api.verifyEmail({ token: "bad" })).rejects.toMatchObject({
      status: 400,
      code: "invalid_input",
      message: "invalid or expired token",
      requestId: "req-token",
    });
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("calls the FX rate endpoints with the documented paths and bodies", async () => {
    const fxRate = {
      id: "fx-1",
      from_currency: "USD",
      to_currency: "EUR",
      rate_date: "2026-12-01",
      rate_micros: 900_000,
      version: 1,
      created_at: "2026-12-01T00:00:00Z",
      updated_at: "2026-12-01T00:00:00Z",
    };
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(input);
      if (path === "/v1/fx-rates" && method === "GET") {
        return jsonResponse([fxRate]);
      }
      if (path === "/v1/fx-rates" && method === "POST") {
        return jsonResponse(fxRate, 201);
      }
      if (path === "/v1/fx-rates/fx-1" && method === "PATCH") {
        return jsonResponse({ ...fxRate, rate_micros: 925_000, version: 2 });
      }
      if (path === "/v1/fx-rates/fx-1" && method === "DELETE") {
        return new Response(null, { status: 204 });
      }
      throw new Error("unexpected request " + method + " " + path);
    });
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.fxRates()).resolves.toEqual([fxRate]);
    await expect(
      api.createFxRate({
        from_currency: "USD",
        to_currency: "EUR",
        rate_date: "2026-12-01",
        rate_micros: 900_000,
      }),
    ).resolves.toEqual(fxRate);
    await expect(api.updateFxRate("fx-1", { rate_micros: 925_000 })).resolves.toMatchObject({
      rate_micros: 925_000,
      version: 2,
    });
    await expect(api.deleteFxRate("fx-1")).resolves.toBeUndefined();

    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map(([url]) => url)).toEqual([
      "/v1/fx-rates",
      "/v1/fx-rates",
      "/v1/fx-rates/fx-1",
      "/v1/fx-rates/fx-1",
    ]);
    expect(calls.map(([, init]) => init.method ?? "GET")).toEqual([
      "GET",
      "POST",
      "PATCH",
      "DELETE",
    ]);
    expect(JSON.parse(String(calls[1][1].body))).toEqual({
      from_currency: "USD",
      to_currency: "EUR",
      rate_date: "2026-12-01",
      rate_micros: 900_000,
    });
    expect(JSON.parse(String(calls[2][1].body))).toEqual({ rate_micros: 925_000 });
  });

  it("passes the report and forecast currency query parameters", async () => {
    const fetchMock = vi.fn(async () => jsonResponse({}));
    vi.stubGlobal("fetch", fetchMock);

    await api.monthlyReport("2026-12", "USD");
    await api.monthlyReport("2026-12");
    await api.forecast(6, "usd");
    await api.forecast(6);

    const calls = fetchMock.mock.calls as unknown as [string][];
    expect(calls.map(([url]) => url)).toEqual([
      "/v1/reports/monthly?month=2026-12&currency=USD",
      "/v1/reports/monthly?month=2026-12",
      "/v1/forecast?months=6&currency=usd",
      "/v1/forecast?months=6",
    ]);
  });

  it("calls the AI gateway endpoints with the documented paths and bodies", async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const path = String(input);
      if (path.endsWith("/status")) {
        return jsonResponse({ available: true, providers: 0, master_key: true });
      }
      if (path.endsWith("/providers")) {
        return jsonResponse([]);
      }
      if (path.endsWith("/test") || path.endsWith("/ask") || path.endsWith("/categorize")) {
        return jsonResponse({});
      }
      return new Response(null, { status: 204 });
    });
    vi.stubGlobal("fetch", fetchMock);

    await api.aiStatus();
    await api.aiProviders();
    await api.createAIProvider({
      provider: "openai",
      model: "gpt-4o-mini",
      api_key: "sk-test",
      enabled: true,
    });
    await api.updateAIProvider("p-1", { enabled: false });
    await api.testAIProvider("p-1");
    await api.askAI({ question: "How much did I spend?" });
    await api.categorizeAI({ transaction_id: "t-1", apply: false });
    await api.deleteAIProvider("p-1");

    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map(([url]) => url)).toEqual([
      "/v1/ai/status",
      "/v1/ai/providers",
      "/v1/ai/providers",
      "/v1/ai/providers/p-1",
      "/v1/ai/providers/p-1/test",
      "/v1/ai/ask",
      "/v1/ai/categorize",
      "/v1/ai/providers/p-1",
    ]);
    expect(calls.map(([, init]) => init.method ?? "GET")).toEqual([
      "GET",
      "GET",
      "POST",
      "PATCH",
      "POST",
      "POST",
      "POST",
      "DELETE",
    ]);

    const createBody = JSON.parse(String(calls[2][1].body)) as Record<string, unknown>;
    expect(createBody).toEqual({
      provider: "openai",
      model: "gpt-4o-mini",
      api_key: "sk-test",
      enabled: true,
    });
    const updateBody = JSON.parse(String(calls[3][1].body)) as Record<string, unknown>;
    expect(updateBody).toEqual({ enabled: false });
    const askBody = JSON.parse(String(calls[5][1].body)) as Record<string, unknown>;
    expect(askBody).toEqual({ question: "How much did I spend?" });
    const categorizeBody = JSON.parse(String(calls[6][1].body)) as Record<string, unknown>;
    expect(categorizeBody).toEqual({ transaction_id: "t-1", apply: false });
  });

  it("posts a receipt image to /v1/ai/ocr and returns the extracted fields", async () => {
    const ocrResponse = {
      merchant: "Mock Merchant",
      date: "2026-01-15",
      amount_minor: 1250,
      currency: "EUR",
      provider: "mock",
      model: "mock-1",
      usage: {
        input_tokens: 10,
        output_tokens: 15,
        total_tokens: 25,
        estimated_cost_micros: 0,
      },
    };
    const fetchMock = vi.fn(async () => jsonResponse(ocrResponse));
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.ocrReceipt({ image_base64: "cmVjZWlwdA==" })).resolves.toEqual(
      ocrResponse,
    );

    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("/v1/ai/ocr");
    expect(init.method).toBe("POST");
    expect(JSON.parse(String(init.body))).toEqual({ image_base64: "cmVjZWlwdA==" });
  });

  it("keeps typed OCR failures with their code and details", async () => {
    const fetchMock = vi.fn(async () =>
      jsonResponse(
        {
          error: {
            code: "ai_unavailable",
            message: "no vision-capable AI provider is configured",
            details: { reason: "no_vision_provider" },
            request_id: "req-ocr",
          },
        },
        503,
      ),
    );
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.ocrReceipt({ image_base64: "cmVjZWlwdA==" })).rejects.toMatchObject({
      status: 503,
      code: "ai_unavailable",
      message: "no vision-capable AI provider is configured",
      details: { reason: "no_vision_provider" },
      requestId: "req-ocr",
    });
  });
});

describe("api client in the desktop shell", () => {
  const invoke = vi.fn<
    (command: string, args?: Record<string, unknown>) => Promise<unknown>
  >();

  beforeEach(() => {
    setAccessToken(null);
    configureApiBaseUrl(null);
    invoke.mockReset();
    window.__TAURI__ = { core: { invoke } };
  });

  afterEach(() => {
    delete window.__TAURI__;
    configureApiBaseUrl(null);
    setAccessToken(null);
    vi.unstubAllGlobals();
  });

  it("refreshes through the native keyring command instead of the browser cookie", async () => {
    invoke.mockResolvedValue({
      access_token: "native-access",
      base_url: "https://fin.example.test",
      credentials_persisted: true,
      credentials_notice: null,
    });
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(refreshAccessToken()).resolves.toBe("native-access");
    expect(invoke).toHaveBeenCalledWith("local_refresh_session");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("falls back to the browser cookie refresh when no native session is stored", async () => {
    invoke.mockResolvedValue(null);
    const fetchMock = vi.fn(async () => jsonResponse(tokens));
    vi.stubGlobal("fetch", fetchMock);

    await expect(refreshAccessToken()).resolves.toBe("access-token-1");
    expect(invoke).toHaveBeenCalledWith("local_refresh_session");
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("/v1/auth/refresh");
    expect(init.credentials).toBe("include");
  });

  it("clears native credentials on logout", async () => {
    invoke.mockResolvedValue(undefined);
    const fetchMock = vi.fn(async () => new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);
    setAccessToken("access-1");

    await api.logout();

    expect(invoke).toHaveBeenCalledWith("local_clear_credentials");
  });

  it("clears native credentials when an authenticated request receives a 401", async () => {
    invoke.mockResolvedValue(undefined);
    const fetchMock = vi.fn(async () =>
      errorResponse(401, "invalid_token", "token is not valid"),
    );
    vi.stubGlobal("fetch", fetchMock);
    setAccessToken("stale-token");

    await expect(api.accounts()).rejects.toMatchObject({ status: 401 });
    expect(invoke).toHaveBeenCalledWith("local_clear_credentials");
  });
});

