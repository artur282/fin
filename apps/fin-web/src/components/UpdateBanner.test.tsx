import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const checkLatestRelease = vi.fn();
const desktopReadyVersion = vi.fn();
const nativeAvailable = vi.fn();
const nativeUpdateReadyVersion = vi.fn();

vi.mock("../lib/update", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../lib/update")>();
  return {
    ...actual,
    checkLatestRelease: (...args: unknown[]) => checkLatestRelease(...args),
    desktopReadyVersion: (...args: unknown[]) => desktopReadyVersion(...args),
  };
});

vi.mock("../lib/native", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../lib/native")>();
  return {
    ...actual,
    nativeAvailable: (...args: unknown[]) => nativeAvailable(...args),
    nativeUpdateReadyVersion: (...args: unknown[]) => nativeUpdateReadyVersion(...args),
  };
});

import { UpdateBanner } from "./UpdateBanner";

describe("UpdateBanner", () => {
  beforeEach(() => {
    window.sessionStorage.clear();
    checkLatestRelease.mockReset().mockResolvedValue(null);
    desktopReadyVersion.mockReset().mockResolvedValue(null);
    nativeAvailable.mockReset().mockReturnValue(false);
    nativeUpdateReadyVersion.mockReset().mockResolvedValue(null);
  });

  afterEach(() => {
    cleanup();
  });

  it("shows a web update banner with reload, notes and a dismiss that persists for the session", async () => {
    checkLatestRelease.mockResolvedValue({
      version: "0.3.0",
      url: "https://github.com/artur282/fin/releases/tag/v0.3.0",
    });

    render(<UpdateBanner />);

    expect(await screen.findByRole("status")).toHaveProperty(
      "textContent",
      expect.stringContaining("New version v0.3.0 available."),
    );
    const notes = screen.getByRole("link", { name: "Release notes" });
    expect(notes.getAttribute("href")).toBe(
      "https://github.com/artur282/fin/releases/tag/v0.3.0",
    );
    expect(screen.getByRole("button", { name: "Reload" })).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "Dismiss" }));
    expect(screen.queryByRole("status")).toBeNull();
    expect(window.sessionStorage.getItem("fin.update.dismissed.web")).toBe("0.3.0");
  });

  it("shows the desktop ready-to-restart banner and dismisses it for the session", async () => {
    nativeAvailable.mockReturnValue(true);
    desktopReadyVersion.mockResolvedValue("0.3.0");

    render(<UpdateBanner />);

    expect(await screen.findByRole("status")).toHaveProperty(
      "textContent",
      expect.stringContaining("Version 0.3.0 installed. Restart Fin to use it."),
    );

    fireEvent.click(screen.getByRole("button", { name: "Dismiss" }));
    expect(screen.queryByRole("status")).toBeNull();
    expect(window.sessionStorage.getItem("fin.update.dismissed.desktop")).toBe("0.3.0");
  });
});
