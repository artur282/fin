/**
 * PWA registration and pure routing/caching decisions.
 *
 * The service worker itself is plain JavaScript in public/sw.js because public/
 * is copied verbatim into the build. Its routing and cache-name rules mirror
 * these helpers and src/lib/pwa.test.ts checks both sides together.
 */

declare const __FIN_APP_VERSION__: string;

const appVersion =
  typeof __FIN_APP_VERSION__ !== "undefined" ? __FIN_APP_VERSION__ : "dev";

export const FIN_APP_VERSION = appVersion;

export const SERVICE_WORKER_PATH = "/sw.js";
export const SERVICE_WORKER_CACHE_PREFIX = "fin-static-";
export const SERVICE_WORKER_SCHEMA_VERSION = "1";
export const SERVICE_WORKER_VERSION = `${appVersion}-${SERVICE_WORKER_SCHEMA_VERSION}`;
export const PRECACHE_URLS = [
  "/",
  "/index.html",
  "/manifest.webmanifest",
  "/icon.svg",
] as const;

export type ServiceWorkerRoute = "bypass" | "navigation" | "cache-first";

export interface ServiceWorkerRequestInfo {
  url: string;
  origin: string;
  method?: string;
  mode?: string;
}

export interface ServiceWorkerGate {
  isProduction: boolean;
  hasServiceWorker: boolean;
}

export interface RegisterServiceWorkerOptions {
  isProduction?: boolean;
  serviceWorker?: ServiceWorkerContainer | null;
  version?: string;
  onError?: (error: unknown) => void;
}

/** URL passed to navigator.serviceWorker.register; the query versions the cache. */
export function serviceWorkerUrl(version = SERVICE_WORKER_VERSION): string {
  return `${SERVICE_WORKER_PATH}?v=${encodeURIComponent(version)}`;
}

/** Cache name shared with public/sw.js for a given registration version. */
export function serviceWorkerCacheName(version = SERVICE_WORKER_VERSION): string {
  return `${SERVICE_WORKER_CACHE_PREFIX}${version}`;
}

function isBypassedPath(pathname: string): boolean {
  return (
    pathname === "/v1" ||
    pathname.startsWith("/v1/") ||
    pathname === "/health" ||
    pathname.startsWith("/health/") ||
    pathname === "/sw.js"
  );
}

/** True when a request must reach the network untouched by the worker. */
export function shouldBypassServiceWorker(
  url: string,
  origin: string,
  method = "GET",
): boolean {
  if (method.toUpperCase() !== "GET") {
    return true;
  }
  const parsed = new URL(url);
  return parsed.origin !== origin || isBypassedPath(parsed.pathname);
}

export function isNavigationRequest(mode: string | undefined): boolean {
  return mode === "navigate";
}

export function isStaticAssetPath(pathname: string): boolean {
  return (
    pathname === "/index.html" ||
    pathname === "/manifest.webmanifest" ||
    pathname === "/icon.svg" ||
    pathname.startsWith("/assets/") ||
    pathname.startsWith("/fonts/") ||
    /\.(?:css|js|svg|png|jpe?g|webp|ico|woff2?|ttf|otf)$/i.test(pathname)
  );
}

export function serviceWorkerRoute(
  request: ServiceWorkerRequestInfo,
): ServiceWorkerRoute {
  if (shouldBypassServiceWorker(request.url, request.origin, request.method)) {
    return "bypass";
  }
  if (isNavigationRequest(request.mode)) {
    return "navigation";
  }
  const { pathname } = new URL(request.url);
  return isStaticAssetPath(pathname) ? "cache-first" : "bypass";
}

export function shouldRegisterServiceWorker({
  isProduction,
  hasServiceWorker,
}: ServiceWorkerGate): boolean {
  return isProduction && hasServiceWorker;
}

function detectedServiceWorker(): ServiceWorkerContainer | null {
  if (typeof navigator === "undefined" || !("serviceWorker" in navigator)) {
    return null;
  }
  return navigator.serviceWorker ?? null;
}

/**
 * Registers the app-shell worker only in production builds when the browser
 * exposes Service Workers. Failures leave the online app untouched and are
 * reported through onError instead of rejecting the page boot.
 */
export async function registerServiceWorker(
  options: RegisterServiceWorkerOptions = {},
): Promise<ServiceWorkerRegistration | null> {
  const isProduction = options.isProduction ?? import.meta.env.PROD;
  const container =
    options.serviceWorker === undefined
      ? detectedServiceWorker()
      : options.serviceWorker;
  if (container === null) {
    return null;
  }
  if (!shouldRegisterServiceWorker({ isProduction, hasServiceWorker: true })) {
    return null;
  }

  try {
    return await container.register(serviceWorkerUrl(options.version), {
      updateViaCache: "none",
    });
  } catch (error) {
    options.onError?.(error);
    return null;
  }
}
