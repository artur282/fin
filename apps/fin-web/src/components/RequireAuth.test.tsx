import { cleanup, render, screen } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { saveLocalOnboarding } from "../lib/onboarding";

const mocks = vi.hoisted(() => ({
  auth: {
    status: "authenticated" as string,
    mode: "server" as "browser" | "local" | "server",
    user: null as { id: string; email: string; base_currency: string; created_at: string; onboarding_completed?: boolean } | null,
    signOut: vi.fn(async () => undefined),
  },
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => mocks.auth,
}));

vi.mock("./SyncBar", () => ({ SyncBar: () => null }));
vi.mock("./UpdateBanner", () => ({ UpdateBanner: () => null }));

import { RequireAuth } from "./Layout";

function renderRoutes(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route element={<RequireAuth />}>
          <Route path="/onboarding" element={<p>Onboarding screen</p>} />
          <Route path="/" element={<p>Home screen</p>} />
        </Route>
        <Route path="/welcome" element={<p>Welcome screen</p>} />
        <Route path="/login" element={<p>Login screen</p>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe("RequireAuth onboarding guard", () => {
  beforeEach(() => {
    localStorage.clear();
    mocks.auth.status = "authenticated";
    mocks.auth.mode = "server";
    mocks.auth.user = {
      id: "user-1",
      email: "new@example.com",
      base_currency: "EUR",
      created_at: "2026-12-25T10:00:00Z",
      onboarding_completed: false,
    };
  });

  afterEach(() => {
    cleanup();
    localStorage.clear();
  });

  it("redirects an incomplete server account from the app to onboarding", () => {
    renderRoutes("/");
    expect(screen.getByText("Onboarding screen")).toBeTruthy();
    expect(screen.queryByText("Home screen")).toBeNull();
  });

  it("lets a completed server account use the app", () => {
    mocks.auth.user = { ...mocks.auth.user!, onboarding_completed: true };
    renderRoutes("/");
    expect(screen.getByText("Home screen")).toBeTruthy();
    expect(screen.getByRole("navigation", { name: "Main" })).toBeTruthy();
  });

  it("treats missing onboarding fields as completed for legacy accounts", () => {
    const { onboarding_completed: _ignored, ...legacy } = mocks.auth.user!;
    void _ignored;
    mocks.auth.user = legacy;
    renderRoutes("/");
    expect(screen.getByText("Home screen")).toBeTruthy();
  });

  it("redirects a local profile without local completion and allows it once saved", () => {
    mocks.auth.mode = "local";
    mocks.auth.user = {
      id: "profile-local-1",
      email: "On this device",
      base_currency: "EUR",
      created_at: "2026-12-25T10:00:00Z",
    };
    renderRoutes("/");
    expect(screen.getByText("Onboarding screen")).toBeTruthy();

    cleanup();
    saveLocalOnboarding("profile-local-1", { completed: true });
    renderRoutes("/");
    expect(screen.getByText("Home screen")).toBeTruthy();
  });

  it("keeps the onboarding route itself rendered without the app shell", () => {
    renderRoutes("/onboarding");
    expect(screen.getByText("Onboarding screen")).toBeTruthy();
    expect(screen.queryByRole("navigation", { name: "Main" })).toBeNull();
  });
});
