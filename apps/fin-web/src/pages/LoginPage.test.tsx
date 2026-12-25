import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  signIn: vi.fn(async (_user: unknown) => undefined),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    status: "anonymous",
    user: null,
    signIn: mocks.signIn,
    signOut: vi.fn(async () => undefined),
  }),
}));

import { setAccessToken } from "../lib/api";
import { LoginPage } from "./LoginPage";

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function stubRegistrationStatus(open: boolean) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () =>
      jsonResponse({ registration_open: open, single_user: true }),
    ),
  );
}

describe("LoginPage", () => {
  afterEach(() => {
    cleanup();
    mocks.signIn.mockClear();
    setAccessToken(null);
    vi.unstubAllGlobals();
  });

  it("renders labelled fields and the owner-account link while registration is open", async () => {
    stubRegistrationStatus(true);
    render(
      <MemoryRouter>
        <LoginPage />
      </MemoryRouter>,
    );

    const email = screen.getByLabelText("Email");
    expect(email.getAttribute("type")).toBe("email");
    expect(email.hasAttribute("required")).toBe(true);

    const password = screen.getByLabelText("Password");
    expect(password.getAttribute("type")).toBe("password");
    expect(password.hasAttribute("required")).toBe(true);

    expect(screen.getByRole("button", { name: "Sign in" })).toBeTruthy();
    expect(
      (await screen.findByRole("link", { name: "Create owner account" })).getAttribute(
        "href",
      ),
    ).toBe("/register");
  });

  it("hides the registration link once the personal instance has its owner", async () => {
    stubRegistrationStatus(false);
    render(
      <MemoryRouter>
        <LoginPage />
      </MemoryRouter>,
    );

    expect(
      await screen.findByText(
        /registration is closed because the owner account already exists/,
      ),
    ).toBeTruthy();
    expect(
      screen.queryByRole("link", { name: "Create owner account" }),
    ).toBeNull();
  });

  it("links to password recovery and shows a session notice", () => {
    stubRegistrationStatus(false);
    render(
      <MemoryRouter
        initialEntries={[
          {
            pathname: "/login",
            state: { notice: "Password reset. Sign in with your new password." },
          },
        ]}
      >
        <LoginPage />
      </MemoryRouter>,
    );

    expect(
      screen.getByRole("link", { name: "Forgot password?" }).getAttribute("href"),
    ).toBe("/forgot-password");
    expect(screen.getByRole("status").textContent).toContain("Password reset.");
  });

  it("sends an incomplete user to onboarding after signing in", async () => {
    const user = {
      id: "user-1",
      email: "new@example.com",
      base_currency: "EUR",
      preferred_language: "en",
      onboarding_completed: false,
      created_at: "2026-12-25T10:00:00Z",
    };
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url === "/v1/auth/registration-status") {
          return jsonResponse({ registration_open: false, single_user: true });
        }
        if (url === "/v1/auth/login") {
          return jsonResponse({
            user,
            tokens: {
              access_token: "access-1",
              refresh_token: "refresh-1",
              token_type: "bearer",
              expires_in: 900,
            },
          });
        }
        throw new Error("unexpected request " + url);
      }),
    );
    render(
      <MemoryRouter initialEntries={["/login"]}>
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route path="/onboarding" element={<p>Onboarding tour</p>} />
          <Route path="/" element={<p>Dashboard</p>} />
        </Routes>
      </MemoryRouter>,
    );

    fireEvent.change(screen.getByLabelText("Email"), {
      target: { value: "new@example.com" },
    });
    fireEvent.change(screen.getByLabelText("Password"), {
      target: { value: "password123" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }));

    await waitFor(() => expect(mocks.signIn).toHaveBeenCalledWith(user));
    expect(await screen.findByText("Onboarding tour")).toBeTruthy();
  });
});
