import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { setAccessToken } from "../lib/api";
import { ForgotPasswordPage } from "./ForgotPasswordPage";

const FORGOT_MESSAGE = "if the email is registered, a password reset link has been sent";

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

function renderPage() {
  return render(
    <MemoryRouter initialEntries={["/forgot-password"]}>
      <Routes>
        <Route path="/forgot-password" element={<ForgotPasswordPage />} />
        <Route path="/login" element={<p>Login screen</p>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe("ForgotPasswordPage", () => {
  beforeEach(() => {
    setAccessToken(null);
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("validates the email and shows the generic success notice", async () => {
    const fetchMock = vi.fn(async () => jsonResponse({ message: FORGOT_MESSAGE }, 202));
    vi.stubGlobal("fetch", fetchMock);
    renderPage();

    const form = screen.getByRole("button", { name: "Send reset link" }).closest("form");
    if (!form) {
      throw new Error("Forgot password form not found");
    }
    fireEvent.submit(form);
    expect((await screen.findByRole("alert")).textContent).toContain("Enter your email.");
    expect(fetchMock).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText("Email"), {
      target: { value: " User@Example.com " },
    });
    fireEvent.click(screen.getByRole("button", { name: "Send reset link" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("/v1/auth/password/forgot");
    expect(init.method).toBe("POST");
    expect(JSON.parse(String(init.body))).toEqual({ email: "User@Example.com" });
    expect((await screen.findByRole("status")).textContent).toContain(FORGOT_MESSAGE);
    expect(screen.getByRole("link", { name: "Sign in" }).getAttribute("href")).toBe("/login");
  });

  it("shows the typed API error with its request id", async () => {
    const fetchMock = vi.fn(async () =>
      errorResponse(429, "rate_limited", "rate limit exceeded", "req-forgot"),
    );
    vi.stubGlobal("fetch", fetchMock);
    renderPage();

    fireEvent.change(screen.getByLabelText("Email"), {
      target: { value: "user@example.com" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Send reset link" }));

    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain("rate limit exceeded");
    expect(alert.textContent).toContain("req-forgot");
    expect(screen.queryByRole("status")).toBeNull();
  });
});
