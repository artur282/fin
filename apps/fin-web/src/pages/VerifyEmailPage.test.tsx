import { StrictMode } from "react";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { configureApiBaseUrl, setAccessToken } from "../lib/api";
import { VerifyEmailPage } from "./VerifyEmailPage";

const RESEND_MESSAGE =
  "if the account exists and is unverified, a verification link has been sent";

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

function renderPage(entry: string, strict = false) {
  const tree = (
    <MemoryRouter initialEntries={[entry]}>
      <Routes>
        <Route path="/verify-email" element={<VerifyEmailPage />} />
        <Route path="/login" element={<p>Login screen</p>} />
      </Routes>
    </MemoryRouter>
  );
  return render(strict ? <StrictMode>{tree}</StrictMode> : tree);
}

describe("VerifyEmailPage", () => {
  beforeEach(() => {
    setAccessToken(null);
    configureApiBaseUrl(null);
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("verifies the query token once, even under StrictMode, and shows success", async () => {
    const fetchMock = vi.fn(async () => new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);
    renderPage("/verify-email?token=verify-token", true);

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("/v1/auth/email/verify");
    expect(init.method).toBe("POST");
    expect(JSON.parse(String(init.body))).toEqual({ token: "verify-token" });
    expect(await screen.findByText("Email verified. You can sign in now.")).toBeTruthy();
    expect(screen.queryByLabelText("Email")).toBeNull();
    expect(
      screen.getByRole("link", { name: "Back to sign in" }).getAttribute("href"),
    ).toBe("/login");
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("shows the typed token error and offers to resend the verification email", async () => {
    const fetchMock = vi.fn(async () =>
      errorResponse(400, "invalid_input", "invalid or expired token", "req-verify"),
    );
    vi.stubGlobal("fetch", fetchMock);
    renderPage("/verify-email?token=expired-token");

    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain("invalid or expired token");
    expect(alert.textContent).toContain("req-verify");
    expect(screen.getByLabelText("Email")).toBeTruthy();
    expect(
      screen.getByRole("button", { name: "Resend verification email" }),
    ).toBeTruthy();
  });

  it("explains a missing token and exposes the resend form without calling verify", () => {
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
    renderPage("/verify-email");

    expect(screen.getByRole("alert").textContent).toContain(
      "This verification link is missing a token.",
    );
    expect(screen.getByLabelText("Email")).toBeTruthy();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("validates the resend email and shows the generic success notice", async () => {
    const fetchMock = vi.fn(async () => jsonResponse({ message: RESEND_MESSAGE }, 202));
    vi.stubGlobal("fetch", fetchMock);
    renderPage("/verify-email");

    const form = screen
      .getByRole("button", { name: "Resend verification email" })
      .closest("form");
    if (!form) {
      throw new Error("Resend form not found");
    }
    fireEvent.submit(form);
    expect(await screen.findByText("Enter your email.")).toBeTruthy();
    expect(fetchMock).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText("Email"), {
      target: { value: " User@Example.com " },
    });
    fireEvent.click(screen.getByRole("button", { name: "Resend verification email" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("/v1/auth/email/resend");
    expect(init.method).toBe("POST");
    expect(JSON.parse(String(init.body))).toEqual({ email: "User@Example.com" });
    expect((await screen.findByRole("status")).textContent).toContain(RESEND_MESSAGE);
  });

  it("shows the typed error when the resend is rate limited", async () => {
    const fetchMock = vi.fn(async () =>
      errorResponse(429, "rate_limited", "rate limit exceeded", "req-resend"),
    );
    vi.stubGlobal("fetch", fetchMock);
    renderPage("/verify-email");

    fireEvent.change(screen.getByLabelText("Email"), {
      target: { value: "user@example.com" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Resend verification email" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    const alerts = await screen.findAllByRole("alert");
    expect(
      alerts.some(
        (alert) =>
          (alert.textContent ?? "").includes("rate limit exceeded") &&
          (alert.textContent ?? "").includes("req-resend"),
      ),
    ).toBe(true);
    expect(screen.queryByRole("status")).toBeNull();
  });
});
