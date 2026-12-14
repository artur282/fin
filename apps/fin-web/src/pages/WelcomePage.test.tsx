import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  auth: {
    status: "unconfigured" as string,
    useOnDevice: vi.fn(async () => undefined),
  },
  nativeAvailable: vi.fn(() => true),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => mocks.auth,
}));

vi.mock("../lib/native", () => ({
  nativeAvailable: mocks.nativeAvailable,
  nativeErrorMessage: (error: unknown) => String(error),
}));

import { WelcomePage } from "./WelcomePage";

function renderPage() {
  return render(
    <MemoryRouter initialEntries={["/welcome"]}>
      <Routes>
        <Route path="/welcome" element={<WelcomePage />} />
        <Route path="/" element={<p>Home screen</p>} />
        <Route path="/login" element={<p>Login screen</p>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe("WelcomePage", () => {
  beforeEach(() => {
    mocks.auth.status = "unconfigured";
    mocks.auth.useOnDevice.mockReset();
    mocks.auth.useOnDevice.mockResolvedValue(undefined);
    mocks.nativeAvailable.mockReturnValue(true);
  });

  afterEach(() => {
    cleanup();
  });

  it("offers both first-run choices in a native install without a profile", () => {
    renderPage();

    expect(screen.getByRole("button", { name: "Use on this device" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "Connect to a server" })).toBeTruthy();
    expect(screen.getByText("Choose how to use Fin")).toBeTruthy();
  });

  it("starts a local profile and enters the app", async () => {
    renderPage();

    fireEvent.click(screen.getByRole("button", { name: "Use on this device" }));
    await waitFor(() => expect(mocks.auth.useOnDevice).toHaveBeenCalledTimes(1));
    expect(await screen.findByText("Home screen")).toBeTruthy();
  });

  it("opens the existing login flow for a server", async () => {
    renderPage();

    fireEvent.click(screen.getByRole("button", { name: "Connect to a server" }));
    expect(await screen.findByText("Login screen")).toBeTruthy();
  });

  it("keeps the browser on its existing login page", () => {
    mocks.nativeAvailable.mockReturnValue(false);
    renderPage();

    expect(screen.getByText("Home screen")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Use on this device" })).toBeNull();
  });

  it("reports a store failure and stays on the welcome", async () => {
    mocks.auth.useOnDevice.mockRejectedValue("the local store is unavailable");
    renderPage();

    fireEvent.click(screen.getByRole("button", { name: "Use on this device" }));
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "the local store is unavailable",
    );
    expect(screen.queryByText("Home screen")).toBeNull();
  });
});