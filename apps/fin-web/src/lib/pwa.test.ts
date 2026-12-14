import { describe, expect, it, vi } from "vitest";

import swSource from "../../public/sw.js?raw";

import {
  SERVICE_WORKER_CACHE_PREFIX,
  SERVICE_WORKER_PATH,
  SERVICE_WORKER_VERSION,
  registerServiceWorker,
  serviceWorkerCacheName,
  serviceWorkerRoute,
  serviceWorkerUrl,
  shouldRegisterServiceWorker,
} from "./pwa";

const ORIGIN = "https://fin.test";

interface MockResponseInit {
  status?: number;
  statusText?: string;
  headers?: Record<string, string>;
}

class MockResponse {
  readonly status: number;
  readonly statusText: string;
  readonly ok: boolean;
  readonly headers: Record<string, string>;
  readonly bodyText: string;

  constructor(body = "", init: MockResponseInit = {}) {
    this.status = init.status ?? 200;
    this.ok = this.status >= 200 && this.status < 300;
    this.statusText = init.statusText ?? (this.ok ? "OK" : "Error");
    this.headers = init.headers ?? {};
    this.bodyText = body;
  }

  clone(): MockResponse {
    return new MockResponse(this.bodyText, {
      status: this.status,
      statusText: this.statusText,
      headers: { ...this.headers },
    });
  }

  async text(): Promise<string> {
    return this.bodyText;
  }
}

interface MockRequest {
  url: string;
  method: string;
  mode: string;
}

function requestKey(input: string | { url: string }): string {
  const raw = typeof input === "string" ? input : input.url;
  return new URL(raw, ORIGIN).href;
}

class MockCache {
  readonly entries = new Map<string, MockResponse>();
  readonly addAll = vi.fn(async (urls: string[]) => {
    for (const url of urls) {
      this.entries.set(requestKey(url), new MockResponse(`precache:${url}`));
    }
  });

  async match(input: string | { url: string }): Promise<MockResponse | undefined> {
    return this.entries.get(requestKey(input))?.clone();
  }

  async put(input: string | { url: string }, response: MockResponse): Promise<void> {
    this.entries.set(requestKey(input), response.clone());
  }
}

type FetchImpl = (request: MockRequest) => Promise<MockResponse>;
type Listener = (event: unknown) => void;

interface FetchEventStub {
  request: MockRequest;
  respondWith: ReturnType<typeof vi.fn<(response: Promise<MockResponse>) => void>>;
}

function createServiceWorkerHarness(options: { href?: string; fetch?: FetchImpl } = {}) {
  const listeners = new Map<string, Listener[]>();
  const cacheMap = new Map<string, MockCache>();
  const fetchMock = vi.fn<FetchImpl>(
    options.fetch ?? (async () => new MockResponse("<html>Fin</html>")),
  );

  const caches = {
    open: vi.fn(async (name: string) => {
      let cache = cacheMap.get(name);
      if (!cache) {
        cache = new MockCache();
        cacheMap.set(name, cache);
      }
      return cache;
    }),
    keys: vi.fn(async () => [...cacheMap.keys()]),
    delete: vi.fn(async (name: string) => cacheMap.delete(name)),
    match: vi.fn(async (input: string | { url: string }) => {
      for (const cache of cacheMap.values()) {
        const hit = await cache.match(input);
        if (hit) {
          return hit;
        }
      }
      return undefined;
    }),
  };

  const workerSelf = {
    location: new URL(options.href ?? `${ORIGIN}/sw.js?v=0.1.3-1`),
    addEventListener: (type: string, listener: Listener) => {
      const list = listeners.get(type) ?? [];
      list.push(listener);
      listeners.set(type, list);
    },
  };

  const install = new Function(
    "self",
    "caches",
    "fetch",
    "Response",
    "URL",
    swSource,
  ) as (
    self: typeof workerSelf,
    cacheStorage: typeof caches,
    fetch: typeof fetchMock,
    Response: typeof MockResponse,
    url: typeof URL,
  ) => void;
  install(workerSelf, caches, fetchMock, MockResponse, URL);

  const dispatchFetch = (request: Partial<MockRequest> & { url: string }): FetchEventStub => {
    const event: FetchEventStub = {
      request: { method: "GET", mode: "cors", ...request },
      respondWith: vi.fn<(response: Promise<MockResponse>) => void>(),
    };
    for (const listener of listeners.get("fetch") ?? []) {
      listener(event);
    }
    return event;
  };

  const dispatchLifecycle = async (type: "install" | "activate"): Promise<void> => {
    const waiting: Promise<unknown>[] = [];
    const event = {
      waitUntil: (promise: Promise<unknown>) => {
        waiting.push(promise);
      },
    };
    for (const listener of listeners.get(type) ?? []) {
      listener(event);
    }
    await Promise.all(waiting);
  };

  return { caches, fetchMock, dispatchFetch, dispatchLifecycle };
}

describe("PWA helpers", () => {
  it("builds a versioned service worker URL and cache name", () => {
    expect(SERVICE_WORKER_PATH).toBe("/sw.js");
    expect(serviceWorkerUrl("0.1.3-1")).toBe("/sw.js?v=0.1.3-1");
    expect(serviceWorkerCacheName("0.1.3-1")).toBe(
      `${SERVICE_WORKER_CACHE_PREFIX}0.1.3-1`,
    );
    expect(serviceWorkerCacheName("0.1.3-1")).toBe("fin-static-0.1.3-1");
    expect(SERVICE_WORKER_VERSION).toMatch(/^\d+\.\d+\.\d+-\d+$/);
    expect(serviceWorkerUrl()).toBe(
      `/sw.js?v=${encodeURIComponent(SERVICE_WORKER_VERSION)}`,
    );
  });

  it("routes navigations to network-first and same-origin static assets to cache-first", () => {
    expect(serviceWorkerRoute({ url: `${ORIGIN}/accounts`, origin: ORIGIN, mode: "navigate" })).toBe(
      "navigation",
    );
    expect(
      serviceWorkerRoute({ url: `${ORIGIN}/assets/index-abc.js`, origin: ORIGIN, mode: "cors" }),
    ).toBe("cache-first");
    expect(
      serviceWorkerRoute({ url: `${ORIGIN}/fonts/archivo.woff2`, origin: ORIGIN, mode: "cors" }),
    ).toBe("cache-first");
    expect(serviceWorkerRoute({ url: `${ORIGIN}/icon.svg`, origin: ORIGIN, mode: "no-cors" })).toBe(
      "cache-first",
    );
    expect(
      serviceWorkerRoute({ url: `${ORIGIN}/manifest.webmanifest`, origin: ORIGIN, mode: "cors" }),
    ).toBe("cache-first");
    expect(
      serviceWorkerRoute({ url: `${ORIGIN}/index.html`, origin: ORIGIN, mode: "cors" }),
    ).toBe("cache-first");
    expect(serviceWorkerRoute({ url: `${ORIGIN}/other`, origin: ORIGIN, mode: "cors" })).toBe(
      "bypass",
    );
  });

  it("never routes /v1, /health, non-GET, the worker script or cross-origin requests", () => {
    const bypassed = [
      { url: `${ORIGIN}/v1`, origin: ORIGIN, mode: "cors" },
      { url: `${ORIGIN}/v1/accounts`, origin: ORIGIN, mode: "cors" },
      { url: `${ORIGIN}/health`, origin: ORIGIN, mode: "cors" },
      { url: `${ORIGIN}/index.html`, origin: ORIGIN, method: "POST", mode: "cors" },
      { url: `${ORIGIN}/assets/index-abc.js`, origin: ORIGIN, method: "DELETE", mode: "cors" },
      { url: "https://cdn.example.com/icon.svg", origin: ORIGIN, mode: "cors" },
      { url: `${ORIGIN}/sw.js?v=1`, origin: ORIGIN, mode: "cors" },
    ];
    for (const request of bypassed) {
      expect(serviceWorkerRoute(request)).toBe("bypass");
    }
  });
});

describe("registerServiceWorker", () => {
  const registration = { scope: "/" } as unknown as ServiceWorkerRegistration;

  function mockContainer(register: ReturnType<typeof vi.fn>) {
    return { register } as unknown as ServiceWorkerContainer;
  }

  it("registers the versioned worker with updateViaCache none only in production", async () => {
    const register = vi.fn(async () => registration);
    const result = await registerServiceWorker({
      isProduction: true,
      serviceWorker: mockContainer(register),
    });

    expect(result).toBe(registration);
    expect(register).toHaveBeenCalledWith(serviceWorkerUrl(SERVICE_WORKER_VERSION), {
      updateViaCache: "none",
    });
  });

  it("skips registration in development or when service workers are unavailable", async () => {
    const register = vi.fn(async () => registration);

    await expect(
      registerServiceWorker({ isProduction: false, serviceWorker: mockContainer(register) }),
    ).resolves.toBeNull();
    await expect(
      registerServiceWorker({ isProduction: true, serviceWorker: null }),
    ).resolves.toBeNull();
    expect(register).not.toHaveBeenCalled();

    expect(shouldRegisterServiceWorker({ isProduction: true, hasServiceWorker: true })).toBe(true);
    expect(shouldRegisterServiceWorker({ isProduction: false, hasServiceWorker: true })).toBe(
      false,
    );
    expect(shouldRegisterServiceWorker({ isProduction: true, hasServiceWorker: false })).toBe(
      false,
    );
  });

  it("detects navigator.serviceWorker when no container is injected", async () => {
    const register = vi.fn(async () => registration);
    const original = Object.getOwnPropertyDescriptor(navigator, "serviceWorker");
    Object.defineProperty(navigator, "serviceWorker", {
      configurable: true,
      value: mockContainer(register),
    });
    try {
      await expect(registerServiceWorker({ isProduction: true })).resolves.toBe(registration);
      expect(register).toHaveBeenCalledTimes(1);
    } finally {
      if (original) {
        Object.defineProperty(navigator, "serviceWorker", original);
      } else {
        delete (navigator as { serviceWorker?: ServiceWorkerContainer }).serviceWorker;
      }
    }
  });

  it("resolves null and reports registration failures through onError", async () => {
    const error = new Error("registration denied");
    const register = vi.fn(async () => {
      throw error;
    });
    const onError = vi.fn();

    await expect(
      registerServiceWorker({
        isProduction: true,
        serviceWorker: mockContainer(register),
        onError,
      }),
    ).resolves.toBeNull();
    expect(onError).toHaveBeenCalledWith(error);
  });
});

describe("public/sw.js", () => {
  it("never intercepts /v1, /health, non-GET, the worker script or cross-origin requests", () => {
    const sw = createServiceWorkerHarness();
    const bypassed: Array<Partial<MockRequest> & { url: string }> = [
      { url: `${ORIGIN}/v1`, mode: "cors" },
      { url: `${ORIGIN}/v1/accounts`, mode: "cors" },
      { url: `${ORIGIN}/health`, mode: "cors" },
      { url: `${ORIGIN}/accounts`, method: "POST", mode: "navigate" },
      { url: `${ORIGIN}/assets/index.js`, method: "DELETE", mode: "cors" },
      { url: "https://cdn.example.com/icon.svg", mode: "cors" },
      { url: `${ORIGIN}/sw.js`, mode: "cors" },
    ];

    for (const request of bypassed) {
      const event = sw.dispatchFetch(request);
      expect(event.respondWith).not.toHaveBeenCalled();
    }
    expect(sw.fetchMock).not.toHaveBeenCalled();
  });

  it("serves navigations network-first and falls back to cached /index.html offline", async () => {
    const shell = new MockResponse("<html>Fin shell</html>");
    let online = true;
    const sw = createServiceWorkerHarness({
      fetch: async () => {
        if (!online) {
          throw new Error("offline");
        }
        return shell;
      },
    });

    const first = sw.dispatchFetch({ url: `${ORIGIN}/accounts`, mode: "navigate" });
    expect(first.respondWith).toHaveBeenCalledTimes(1);
    const onlineResponse = await first.respondWith.mock.calls[0][0];
    expect(onlineResponse.status).toBe(200);
    expect(await onlineResponse.text()).toBe("<html>Fin shell</html>");

    online = false;
    const second = sw.dispatchFetch({ url: `${ORIGIN}/transactions`, mode: "navigate" });
    const offlineResponse = await second.respondWith.mock.calls[0][0];
    expect(await offlineResponse.text()).toBe("<html>Fin shell</html>");
    expect(sw.fetchMock).toHaveBeenCalledTimes(2);
  });

  it("returns a 503 offline response when no shell has been cached", async () => {
    const sw = createServiceWorkerHarness({
      fetch: async () => {
        throw new Error("offline");
      },
    });
    const event = sw.dispatchFetch({ url: `${ORIGIN}/`, mode: "navigate" });
    const response = await event.respondWith.mock.calls[0][0];
    expect(response.status).toBe(503);
    expect(await response.text()).toMatch(/offline/i);
  });

  it("serves same-origin static assets cache-first and caches only 200 responses", async () => {
    const network = vi.fn<FetchImpl>(async (request) => {
      if (request.url.endsWith("/missing.js")) {
        return new MockResponse("missing", { status: 404 });
      }
      return new MockResponse(`network:${request.url}`);
    });
    const sw = createServiceWorkerHarness({ fetch: network });
    const asset = { url: `${ORIGIN}/assets/index-abc.js`, mode: "cors" };

    const first = sw.dispatchFetch(asset);
    expect(await (await first.respondWith.mock.calls[0][0]).text()).toBe(`network:${asset.url}`);
    const second = sw.dispatchFetch(asset);
    expect(await (await second.respondWith.mock.calls[0][0]).text()).toBe(`network:${asset.url}`);
    expect(network).toHaveBeenCalledTimes(1);

    const missing = { url: `${ORIGIN}/assets/missing.js`, mode: "cors" };
    const missingFirst = sw.dispatchFetch(missing);
    expect((await missingFirst.respondWith.mock.calls[0][0]).status).toBe(404);
    const missingSecond = sw.dispatchFetch(missing);
    expect((await missingSecond.respondWith.mock.calls[0][0]).status).toBe(404);
    expect(network).toHaveBeenCalledTimes(3);
  });

  it("intercepts fonts, icon, manifest and index.html through the static path", async () => {
    const sw = createServiceWorkerHarness({
      fetch: async (request) => new MockResponse(`network:${request.url}`),
    });
    const urls = [
      `${ORIGIN}/fonts/archivo.woff2`,
      `${ORIGIN}/icon.svg`,
      `${ORIGIN}/manifest.webmanifest`,
      `${ORIGIN}/index.html`,
    ];

    for (const url of urls) {
      const event = sw.dispatchFetch({ url, mode: "cors" });
      expect(event.respondWith).toHaveBeenCalledTimes(1);
      const response = await event.respondWith.mock.calls[0][0];
      expect(response.status).toBe(200);
    }
  });

  it("precaches the app shell under the cache name from the registration version", async () => {
    const sw = createServiceWorkerHarness({
      href: `${ORIGIN}/sw.js?v=0.1.3-1`,
    });
    await sw.dispatchLifecycle("install");
    const cache = await sw.caches.open("fin-static-0.1.3-1");

    expect(cache.addAll).toHaveBeenCalledWith([
      "/",
      "/index.html",
      "/manifest.webmanifest",
      "/icon.svg",
    ]);
    for (const path of ["/", "/index.html", "/manifest.webmanifest", "/icon.svg"]) {
      expect(await cache.match(path)).toBeDefined();
    }
  });

  it("cleans up older Fin caches on activate and keeps the current cache", async () => {
    const sw = createServiceWorkerHarness({
      href: `${ORIGIN}/sw.js?v=0.1.3-1`,
    });
    await sw.caches.open("fin-static-0.1.1-1");
    await sw.caches.open("fin-static-0.1.2-1");
    await sw.caches.open("fin-static-0.1.3-1");
    await sw.caches.open("unrelated-cache");

    await sw.dispatchLifecycle("activate");

    expect(await sw.caches.keys()).toEqual(["fin-static-0.1.3-1", "unrelated-cache"]);
  });
});
