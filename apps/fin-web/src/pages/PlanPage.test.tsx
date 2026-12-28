import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  mode: "local" as string,
  allocation: vi.fn(),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    status: "authenticated",
    mode: mocks.mode,
    user: { id: "user-1", base_currency: "USD" },
    profile: null,
  }),
}));

vi.mock("../lib/api", () => ({
  api: new Proxy({}, { get: () => mocks.allocation }),
  describeError: (error: unknown) => ({ message: String(error), requestId: null }),
}));

import { PlanPage } from "./PlanPage";

describe("PlanPage local mode", () => {
  afterEach(() => {
    cleanup();
    mocks.allocation.mockReset();
    mocks.mode = "local";
  });

  it("shows a device-only notice instead of calling planning endpoints", () => {
    render(<PlanPage />);

    expect(
      screen.getByText("Planning is not available in a device-only profile yet."),
    ).toBeTruthy();
    expect(screen.getByText("Planning needs a server connection")).toBeTruthy();
    expect(screen.queryByText("Planned events")).toBeNull();
    expect(mocks.allocation).not.toHaveBeenCalled();
  });
});
