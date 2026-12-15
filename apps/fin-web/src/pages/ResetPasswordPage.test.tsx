import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes, useLocation } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { configureApiBaseUrl, getAccessToken, setAccessToken } from "../lib/api";
import { ResetPasswordPage } from "./ResetPasswordPage";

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

function LoginLocation() {
  const location = useLocation();
  const notice = (location.state as { notice?: string } | null)?.notice ?? "";
  return <p>Login screen: {notice}</p>;
}

function renderPage(entry = "/reset-password?token=reset-token") {
  return render(
    <MemoryRouter initialEntries={[entry]}>
      <Routes>
        <Route path="/reset-password" element={<ResetPasswordPage />} />
        <Route path="/login" element={<LoginLocation />} />
      </Routes>
    </MemoryRouter>,
  );
}

function fillPasswords(password: string, confirmation = password) {
  fireEvent.change(screen.getByLabelText("New password"), {
    target: { value: password },
  });
  fireEvent.change(screen.getByLabelText("Confirm password"), {
    target: { value: confirmation },
  });
}

describe("ResetPasswordPage", () => {
  beforeEach(() => {
    setAccessToken(null);
    configureApiBaseUrl(null);
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    setAccessToken(null);
    configureApiBaseUrl(null);
  });

  it("explains a missing token and links to request a new reset", () => {
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
    renderPage("/reset-password");

    expect(screen.getByRole("alert").textContent).toContain(
      "This reset link is missing a token. Request a new password reset.",
    );
    expect(screen.queryByLabelText("New password")).toBeNull();
    expect(
      screen.getByRole("link", { name: "Request a new reset link" }).getAttribute("href"),
    ).toBe("/forgot-password");
    expect(
      screen.getByRole("link", { name: "Back to sign in" }).getAttribute("href"),
    ).toBe("/login");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("validates the password length and confirmation before calling the API", async () => {
    const fetchMock = vi.fn(async () => new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);
    renderPage();

    fillPasswords("short");
    fireEvent.click(screen.getByRole("button", { name: "Reset password" }));
    expect(
      await screen.findByText("Password must be at least 8 characters."),
    ).toBeTruthy();

    fillPasswords("a".repeat(129));
    fireEvent.click(screen.getByRole("button", { name: "Reset password" }));
    expect(
      await screen.findByText("Password must be at most 128 characters."),
    ).toBeTruthy();

    fillPasswords("new-password-1", "different-1");
    fireEvent.click(screen.getByRole("button", { name: "Reset password" }));
    expect(await screen.findByText("Passwords do not match.")).toBeTruthy();

    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("resets the password, clears the session and returns to login with a notice", async () => {
    const fetchMock = vi.fn(async () => new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);
    setAccessToken("existing-session-token");
    renderPage();

    fillPasswords("abcdefgh");
    fireEvent.click(screen.getByRole("button", { name: "Reset password" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("/v1/auth/password/reset");
    expect(init.method).toBe("POST");
    expect(JSON.parse(String(init.body))).toEqual({
      token: "reset-token",
      new_password: "abcdefgh",
    });
    expect(
      await screen.findByText(
        /Login screen: Password reset\. Sign in with your new password\./,
      ),
    ).toBeTruthy();
    expect(getAccessToken()).toBeNull();
  });

  it("accepts a new password at the 128-character limit", async () => {
    const fetchMock = vi.fn(async () => new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);
    renderPage();

    const password = "a".repeat(128);
    fillPasswords(password);
    fireEvent.click(screen.getByRole("button", { name: "Reset password" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    const [, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(JSON.parse(String(init.body))).toMatchObject({ new_password: password });
    expect(await screen.findByText(/Login screen:/)).toBeTruthy();
  });

  it("shows the typed invalid-token error and offers a new reset link", async () => {
    const fetchMock = vi.fn(async () =>
      errorResponse(400, "invalid_input", "invalid or expired token", "req-reset"),
    );
    vi.stubGlobal("fetch", fetchMock);
    renderPage();

    fillPasswords("abcdefgh");
    fireEvent.click(screen.getByRole("button", { name: "Reset password" }));

    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain("invalid or expired token");
    expect(alert.textContent).toContain("req-reset");
    expect(
      screen.getByRole("link", { name: "Request a new reset link" }).getAttribute("href"),
    ).toBe("/forgot-password");
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(screen.queryByText(/Login screen:/)).toBeNull();
  });
});
