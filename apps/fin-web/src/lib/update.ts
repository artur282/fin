import { FIN_APP_VERSION } from "./pwa";

export interface AvailableUpdate {
  version: string;
  url: string;
}

/** Minimal subset of the Web Storage API used for the per-session throttle. */
export interface StorageLike {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
}

export interface CheckReleaseOptions {
  currentVersion?: string;
  fetchImpl?: typeof fetch;
  enabled?: boolean;
  storage?: StorageLike;
  now?: () => number;
  throttleMs?: number;
}

export const RELEASES_LATEST_URL =
  "https://api.github.com/repos/artur282/fin/releases/latest";

const CHECK_CACHE_KEY = "fin.update.check";
const DEFAULT_THROTTLE_MS = 30 * 60 * 1000;

interface CachedCheck {
  checkedAt: number;
  update: AvailableUpdate | null;
}

export function parseSemver(value: string): [number, number, number] | null {
  const match = /^v?(\d+)\.(\d+)\.(\d+)/.exec(value.trim());
  if (!match) {
    return null;
  }
  return [Number(match[1]), Number(match[2]), Number(match[3])];
}

export function compareSemver(left: string, right: string): number {
  const a = parseSemver(left);
  const b = parseSemver(right);
  if (!a || !b) {
    return 0;
  }
  for (let index = 0; index < 3; index += 1) {
    if (a[index] !== b[index]) {
      return a[index] > b[index] ? 1 : -1;
    }
  }
  return 0;
}

export function isNewerVersion(candidate: string, current: string): boolean {
  return compareSemver(candidate, current) > 0;
}

function defaultStorage(): StorageLike | undefined {
  try {
    if (typeof window !== "undefined" && window.sessionStorage) {
      return window.sessionStorage;
    }
  } catch {
    // Storage can be unavailable (private mode, embedded webviews); skip caching.
  }
  return undefined;
}

function readCachedCheck(storage: StorageLike): CachedCheck | null {
  try {
    const raw = storage.getItem(CHECK_CACHE_KEY);
    if (raw === null) {
      return null;
    }
    const parsed = JSON.parse(raw) as Partial<CachedCheck>;
    if (typeof parsed.checkedAt !== "number") {
      return null;
    }
    if (parsed.update === null) {
      return { checkedAt: parsed.checkedAt, update: null };
    }
    if (typeof parsed.update !== "object") {
      return null;
    }
    const update = parsed.update as Partial<AvailableUpdate>;
    if (typeof update.version !== "string" || typeof update.url !== "string") {
      return null;
    }
    return {
      checkedAt: parsed.checkedAt,
      update: { version: update.version, url: update.url },
    };
  } catch {
    return null;
  }
}

function writeCachedCheck(storage: StorageLike | undefined, value: CachedCheck): void {
  try {
    storage?.setItem(CHECK_CACHE_KEY, JSON.stringify(value));
  } catch {
    // Ignore quota/security errors: the check still works without caching.
  }
}

/**
 * Ask GitHub for the latest release and return it when it is newer than the
 * running web build. Every failure is silent (null): the app never blocks or
 * shows an error for a failed update check. Successful checks are throttled
 * per browser session through sessionStorage.
 */
export async function checkLatestRelease(
  options: CheckReleaseOptions = {},
): Promise<AvailableUpdate | null> {
  if ((options.enabled ?? import.meta.env.PROD) === false) {
    return null;
  }
  const current = (options.currentVersion ?? FIN_APP_VERSION).trim();
  if (parseSemver(current) === null) {
    return null;
  }
  const fetcher = options.fetchImpl ?? fetch;
  if (typeof fetcher !== "function") {
    return null;
  }
  const storage = options.storage ?? defaultStorage();
  const now = options.now ?? (() => Date.now());
  const throttleMs = options.throttleMs ?? DEFAULT_THROTTLE_MS;

  if (storage) {
    const cached = readCachedCheck(storage);
    const age = cached ? now() - cached.checkedAt : Number.POSITIVE_INFINITY;
    if (cached && age >= 0 && age < throttleMs) {
      return cached.update;
    }
  }

  try {
    const response = await fetcher(RELEASES_LATEST_URL, {
      headers: { Accept: "application/vnd.github+json" },
    });
    if (!response.ok) {
      return null;
    }
    const body = (await response.json()) as { tag_name?: unknown; html_url?: unknown };
    const tag = typeof body.tag_name === "string" ? body.tag_name.trim() : "";
    const version = tag.replace(/^v/, "");
    if (parseSemver(version) === null || !isNewerVersion(version, current)) {
      writeCachedCheck(storage, { checkedAt: now(), update: null });
      return null;
    }
    const url =
      typeof body.html_url === "string" && body.html_url.startsWith("https://")
        ? body.html_url
        : `https://github.com/artur282/fin/releases/tag/${encodeURIComponent(tag)}`;
    const update: AvailableUpdate = { version, url };
    writeCachedCheck(storage, { checkedAt: now(), update });
    return update;
  } catch {
    return null;
  }
}

/** Normalize the desktop updater's ready-to-install version, if any. */
export async function desktopReadyVersion(
  invokeReady: () => Promise<unknown>,
): Promise<string | null> {
  try {
    const raw = await invokeReady();
    if (typeof raw !== "string") {
      return null;
    }
    const trimmed = raw.trim().replace(/^v/, "");
    return trimmed.length > 0 ? trimmed : null;
  } catch {
    return null;
  }
}
