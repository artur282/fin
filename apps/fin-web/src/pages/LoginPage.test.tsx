import { cleanup, render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    status: "anonymous",
    user: null,
    signIn: vi.fn(),
    signOut: vi.fn(async () => undefined),
  }),
}));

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
});
