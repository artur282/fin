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
        <Route path="/onboarding" element={<p>Onboarding tour</p>} />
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

function stubApi(registerResponse: () => Response, registrationOpen = true) {
  const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
    const url = String(input);
    if (url === "/v1/auth/registration-status") {
      return jsonResponse({
        registration_open: registrationOpen,
        single_user: true,
      });
    }
    if (url === "/v1/auth/register") {
      return registerResponse();
    }
    throw new Error(`unexpected request: ${url}`);
  });
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

function registerCall(fetchMock: ReturnType<typeof vi.fn>) {
  return fetchMock.mock.calls.find(
    ([input]) => String(input) === "/v1/auth/register",
  );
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
    const fetchMock = stubApi(() => jsonResponse(user, 201));
    renderPage();

    await screen.findByRole("button", { name: "Create account" });
    fillForm();
    fireEvent.click(screen.getByRole("button", { name: "Create account" }));

    await waitFor(() => expect(registerCall(fetchMock)).toBeTruthy());
    const [url, init] = registerCall(fetchMock) as unknown as [string, RequestInit];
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
    stubApi(() => jsonResponse({ user, tokens }, 201));
    renderPage();

    await screen.findByRole("button", { name: "Create account" });
    fillForm();
    fireEvent.click(screen.getByRole("button", { name: "Create account" }));

    await waitFor(() => expect(mocks.signIn).toHaveBeenCalledWith(user));
    expect(await screen.findByText("Dashboard")).toBeTruthy();
    expect(getAccessToken()).toBe("access-1");
  });

  it("opens the first-run onboarding tour for a new account", async () => {
    const newUser = { ...user, onboarding_completed: false };
    stubApi(() => jsonResponse({ user: newUser, tokens }, 201));
    renderPage();

    await screen.findByRole("button", { name: "Create account" });
    fillForm();
    fireEvent.click(screen.getByRole("button", { name: "Create account" }));

    await waitFor(() => expect(mocks.signIn).toHaveBeenCalledWith(newUser));
    expect(await screen.findByText("Onboarding tour")).toBeTruthy();
  });

  it("shows an already-set-up screen pointing to sign in when registration is closed", async () => {
    const fetchMock = stubApi(() => jsonResponse(user, 201), false);
    renderPage();

    expect(
      await screen.findByRole("heading", {
        name: "This instance is already set up",
      }),
    ).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Create account" })).toBeNull();
    expect(screen.queryByLabelText("Email")).toBeNull();
    expect(
      screen.getByRole("link", { name: "Go to sign in" }).getAttribute("href"),
    ).toBe("/login");
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});
