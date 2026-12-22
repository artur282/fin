import { beforeEach, describe, expect, it, vi } from "vitest";
import {
  checkLatestRelease,
  compareSemver,
  desktopReadyVersion,
  isNewerVersion,
  parseSemver,
  RELEASES_LATEST_URL,
} from "./update";

beforeEach(() => {
  window.sessionStorage.clear();
});

function response(body: unknown, ok = true, status = 200): Response {
  return {
    ok,
    status,
    json: async () => body,
  } as unknown as Response;
}

describe("update version helpers", () => {
  it("parses and compares semantic versions", () => {
    expect(parseSemver("v0.2.7")).toEqual([0, 2, 7]);
    expect(parseSemver("0.2.6")).toEqual([0, 2, 6]);
    expect(parseSemver("dev")).toBeNull();
    expect(compareSemver("0.3.0", "0.2.9")).toBe(1);
    expect(compareSemver("0.2.6", "0.2.6")).toBe(0);
    expect(compareSemver("0.2.5", "0.2.6")).toBe(-1);
    expect(isNewerVersion("v0.2.7", "0.2.6")).toBe(true);
    expect(isNewerVersion("v0.2.6", "0.2.6")).toBe(false);
    expect(isNewerVersion("v0.2.5", "0.2.6")).toBe(false);
    expect(isNewerVersion("bad", "0.2.6")).toBe(false);
  });

  it("skips the check outside production or when disabled", async () => {
    const fetchImpl = vi.fn();
    expect(await checkLatestRelease({ fetchImpl, enabled: false })).toBeNull();
    await expect(checkLatestRelease({ fetchImpl, enabled: false })).resolves.toBeNull();
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it("reports a newer release with its notes URL", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(
      response({
        tag_name: "v0.2.7",
        html_url: "https://github.com/artur282/fin/releases/tag/v0.2.7",
      }),
    );
    const result = await checkLatestRelease({
      currentVersion: "0.2.6",
      fetchImpl,
      enabled: true,
    });
    expect(fetchImpl).toHaveBeenCalledWith(RELEASES_LATEST_URL, expect.any(Object));
    expect(result).toEqual({
      version: "0.2.7",
      url: "https://github.com/artur282/fin/releases/tag/v0.2.7",
    });
  });

  it("ignores current, older, malformed or failed responses", async () => {
    const current = vi.fn().mockResolvedValue(
      response({ tag_name: "v0.2.6", html_url: "https://example.test" }),
    );
    expect(
      await checkLatestRelease({ currentVersion: "0.2.6", fetchImpl: current, enabled: true }),
    ).toBeNull();

    const failed = vi.fn().mockResolvedValue(response({}, false, 403));
    expect(
      await checkLatestRelease({ currentVersion: "0.2.6", fetchImpl: failed, enabled: true }),
    ).toBeNull();

    const malformed = vi.fn().mockResolvedValue(response({ tag_name: 42 }));
    expect(
      await checkLatestRelease({ currentVersion: "0.2.6", fetchImpl: malformed, enabled: true }),
    ).toBeNull();

    const throws = vi.fn().mockRejectedValue(new Error("offline"));
    expect(
      await checkLatestRelease({ currentVersion: "0.2.6", fetchImpl: throws, enabled: true }),
    ).toBeNull();
  });
});

describe("desktop ready version", () => {
  it("normalizes the installed update version and swallows errors", async () => {
    expect(await desktopReadyVersion(async () => " v0.2.7 ")).toBe("0.2.7");
    expect(await desktopReadyVersion(async () => "0.2.7")).toBe("0.2.7");
    expect(await desktopReadyVersion(async () => null)).toBeNull();
    expect(await desktopReadyVersion(async () => "   ")).toBeNull();
    expect(
      await desktopReadyVersion(async () => {
        throw new Error("bridge unavailable");
      }),
    ).toBeNull();
  });
});


describe("sessionStorage throttle", () => {
  function memoryStorage() {
    const map = new Map<string, string>();
    return {
      getItem: (key: string) => map.get(key) ?? null,
      setItem: (key: string, value: string) => {
        map.set(key, value);
      },
    };
  }

  it("reuses the cached release within the throttle window and refreshes after expiry", async () => {
    const storage = memoryStorage();
    let now = 1_000_000;
    const fetchImpl = vi.fn().mockResolvedValue(
      response({
        tag_name: "v0.2.7",
        html_url: "https://github.com/artur282/fin/releases/tag/v0.2.7",
      }),
    );

    const first = await checkLatestRelease({
      currentVersion: "0.2.6",
      fetchImpl,
      enabled: true,
      storage,
      now: () => now,
      throttleMs: 1_000,
    });
    expect(first?.version).toBe("0.2.7");
    expect(fetchImpl).toHaveBeenCalledTimes(1);

    now += 500;
    const second = await checkLatestRelease({
      currentVersion: "0.2.6",
      fetchImpl,
      enabled: true,
      storage,
      now: () => now,
      throttleMs: 1_000,
    });
    expect(second?.version).toBe("0.2.7");
    expect(fetchImpl).toHaveBeenCalledTimes(1);

    now += 600;
    await checkLatestRelease({
      currentVersion: "0.2.6",
      fetchImpl,
      enabled: true,
      storage,
      now: () => now,
      throttleMs: 1_000,
    });
    expect(fetchImpl).toHaveBeenCalledTimes(2);
  });

  it("caches a no-update result so repeated checks skip the network", async () => {
    const storage = memoryStorage();
    let now = 2_000_000;
    const fetchImpl = vi.fn().mockResolvedValue(
      response({
        tag_name: "v0.2.6",
        html_url: "https://github.com/artur282/fin/releases/tag/v0.2.6",
      }),
    );

    const first = await checkLatestRelease({
      currentVersion: "0.2.6",
      fetchImpl,
      enabled: true,
      storage,
      now: () => now,
      throttleMs: 1_000,
    });
    expect(first).toBeNull();

    now += 100;
    const second = await checkLatestRelease({
      currentVersion: "0.2.6",
      fetchImpl,
      enabled: true,
      storage,
      now: () => now,
      throttleMs: 1_000,
    });
    expect(second).toBeNull();
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });
});
