/*
 * Fin service worker (issue #48).
 *
 * Plain JavaScript because public/ is copied verbatim into the build. The
 * routing and cache shape mirror the pure decisions in src/lib/pwa.ts.
 * Registration appends ?v=<version> so every build uses a versioned cache.
 */
const FALLBACK_VERSION = "v1";
const CACHE_PREFIX = "fin-static-";
const PRECACHE_URLS = ["/", "/index.html", "/manifest.webmanifest", "/icon.svg"];
const INDEX_URL = "/index.html";

const version = new URL(self.location.href).searchParams.get("v") || FALLBACK_VERSION;
const CACHE_NAME = `${CACHE_PREFIX}${version}`;

function isBypassedPath(pathname) {
  return (
    pathname === "/v1" ||
    pathname.startsWith("/v1/") ||
    pathname === "/health" ||
    pathname.startsWith("/health/") ||
    pathname === "/sw.js"
  );
}

function isStaticAsset(pathname) {
  return (
    pathname === "/index.html" ||
    pathname === "/manifest.webmanifest" ||
    pathname === "/icon.svg" ||
    pathname.startsWith("/assets/") ||
    pathname.startsWith("/fonts/") ||
    /\.(?:css|js|svg|png|jpe?g|webp|ico|woff2?|ttf|otf)$/i.test(pathname)
  );
}

async function networkFirstNavigation(request) {
  try {
    const response = await fetch(request);
    if (response.status === 200) {
      const cache = await caches.open(CACHE_NAME);
      await cache.put(INDEX_URL, response.clone());
    }
    return response;
  } catch {
    // Offline or a network error: serve the cached app shell below.
  }

  const cache = await caches.open(CACHE_NAME);
  const cached = await cache.match(INDEX_URL);
  if (cached) {
    return cached;
  }
  return new Response("Fin is offline.", {
    status: 503,
    statusText: "Offline",
    headers: { "Content-Type": "text/plain; charset=utf-8" },
  });
}

async function cacheFirst(request) {
  const cache = await caches.open(CACHE_NAME);
  const cached = await cache.match(request);
  if (cached) {
    return cached;
  }

  const response = await fetch(request);
  if (response.status === 200) {
    await cache.put(request, response.clone());
  }
  return response;
}

self.addEventListener("install", (event) => {
  event.waitUntil(
    caches.open(CACHE_NAME).then((cache) => cache.addAll(PRECACHE_URLS)),
  );
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches.keys().then((names) =>
      Promise.all(
        names
          .filter((name) => name.startsWith(CACHE_PREFIX) && name !== CACHE_NAME)
          .map((name) => caches.delete(name)),
      ),
    ),
  );
});

self.addEventListener("fetch", (event) => {
  const { request } = event;
  if (request.method !== "GET") {
    return;
  }

  const url = new URL(request.url);
  if (url.origin !== self.location.origin || isBypassedPath(url.pathname)) {
    return;
  }

  if (request.mode === "navigate") {
    event.respondWith(networkFirstNavigation(request));
    return;
  }

  if (isStaticAsset(url.pathname)) {
    event.respondWith(cacheFirst(request));
  }
});
