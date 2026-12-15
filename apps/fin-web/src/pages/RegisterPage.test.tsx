import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes, useLocation } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  signIn: vi.fn(async (_user: unknown) => undefined),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({ signIn: mocks.signIn }),
}));

import { getAccessToken, setAccessToken } from "../lib/api";
import { RegisterPage } from "./RegisterPage";

const user = {
  id: "user-1",
  email: "new@example.com",
  base_currency: "EUR",
  created_at: "2026-01-01T00:00:00Z",
};

const tokens = {
  access_token: "access-1",
  refresh_token: "refresh-1",
  token_type: "bearer",
  expires_in: 900,
};

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function LoginLocation() {
  const location = useLocation();
  const notice = (location.state as { notice?: string } | null)?.notice ?? "";
  return <p>Login screen: {notice}</p>;
}

function renderPage() {
  return render(
    <MemoryRouter initialEntries={["/register"]}>
      <Routes>
        <Route path="/register" element={<RegisterPage />} />
        <Route path="/login" element={<LoginLocation />} />
        <Route path="/" element={<p>Dashboard</p>} />
      </Routes>
    </MemoryRouter>,
  );
}

function fillForm() {
  fireEvent.change(screen.getByLabelText("Email"), {
    target: { value: "new@example.com" },
  });
  fireEvent.change(screen.getByLabelText("Password"), {
    target: { value: "password123" },
  });
}

describe("RegisterPage", () => {
  beforeEach(() => {
    mocks.signIn.mockClear();
    setAccessToken(null);
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    setAccessToken(null);
  });

  it("shows a check-your-email notice when the API returns an account without tokens", async () => {
    const fetchMock = vi.fn(async () => jsonResponse(user, 201));
    vi.stubGlobal("fetch", fetchMock);
    renderPage();

    fillForm();
    fireEvent.click(screen.getByRole("button", { name: "Create account" }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("/v1/auth/register");
    expect(JSON.parse(String(init.body))).toEqual({
      email: "new@example.com",
      password: "password123",
      base_currency: "EUR",
    });
    expect(
      await screen.findByText(
        /Check your email for a verification link before signing in\./,
      ),
    ).toBeTruthy();
    expect(mocks.signIn).not.toHaveBeenCalled();
    expect(getAccessToken()).toBeNull();
  });

  it("signs in and enters the app when registration returns tokens", async () => {
    const fetchMock = vi.fn(async () => jsonResponse({ user, tokens }, 201));
    vi.stubGlobal("fetch", fetchMock);
    renderPage();

    fillForm();
    fireEvent.click(screen.getByRole("button", { name: "Create account" }));

    await waitFor(() => expect(mocks.signIn).toHaveBeenCalledWith(user));
    expect(await screen.findByText("Dashboard")).toBeTruthy();
    expect(getAccessToken()).toBe("access-1");
  });
});
