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

describe("LoginPage", () => {
  afterEach(() => {
    cleanup();
  });

  it("renders labelled fields and an explicit submit button", () => {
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
    expect(screen.getByRole("link", { name: "Register" })).toBeTruthy();
  });

  it("links to password recovery and shows a session notice", () => {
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
