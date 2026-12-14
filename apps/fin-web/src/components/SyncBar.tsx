import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router-dom";

import { getAccessToken } from "../lib/api";
import {
  nativeAvailable,
  nativeErrorMessage,
  nativeStatus,
  nativeSync,
  type NativeStatus,
  type NativeSyncReport,
} from "../lib/native";

import { Button } from "./ui";

/**
 * The base URL the desktop shell dials for a sync: the configured API origin,
 * or this page's origin when the bundle is served same-origin.
 */
function syncApiBase(): string {
  return import.meta.env.VITE_API_URL || window.location.origin;
}

function resultLine(report: NativeSyncReport): string {
  return (
    "Pushed " +
    report.pushed +
    " · Pulled " +
    report.pulled +
    " · Conflicts " +
    report.conflicts
  );
}

/**
 * The offline sync strip for the authenticated shell.
 *
 * It renders only when the native bridge exists: a browser has no local store,
 * so the bar stays invisible and the HTTP client keeps its current behavior.
 */
export function SyncBar() {
  const available = nativeAvailable();
  const [status, setStatus] = useState<NativeStatus | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [syncing, setSyncing] = useState(false);
  const [result, setResult] = useState<NativeSyncReport | null>(null);

  const refresh = useCallback(async () => {
    try {
      setStatus(await nativeStatus());
      setError(null);
    } catch (failure) {
      setError(nativeErrorMessage(failure));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    if (!available) {
      return;
    }
    void refresh();
  }, [available, refresh]);

  if (!available) {
    return null;
  }

  async function handleSync() {
    setSyncing(true);
    setResult(null);
    setError(null);
    try {
      const token = getAccessToken();
      if (token === null) {
        setError("Sign in again before syncing.");
        return;
      }
      setResult(await nativeSync(syncApiBase(), token));
      await refresh();
    } catch (failure) {
      setError(nativeErrorMessage(failure));
    } finally {
      setSyncing(false);
    }
  }

  return (
    <div
      role="region"
      aria-label="Offline sync"
      className="border-b-2 border-[#111] bg-[#f4f4f4] px-4 py-2 md:px-6"
    >
      <div className="mx-auto flex w-full max-w-7xl flex-wrap items-center gap-x-4 gap-y-2">
        {status ? (
          <>
            <p className="text-[10px] font-bold uppercase tracking-[0.12em] text-[#111]">
              Pending {status.pending}
            </p>
            <p className="text-[10px] font-bold uppercase tracking-[0.12em] text-[#5f5f5f]">
              Conflicts {status.conflicts}
            </p>
            {status.conflicts > 0 ? (
              <Link
                to="/conflicts"
                className="text-[10px] font-bold uppercase tracking-[0.12em] text-[#c7261b] underline underline-offset-2"
              >
                Review conflicts
              </Link>
            ) : null}
          </>
        ) : loading ? (
          <p
            role="status"
            className="text-[10px] font-bold uppercase tracking-[0.12em] text-[#5f5f5f]"
          >
            Reading local status…
          </p>
        ) : null}

        <Button
          variant="secondary"
          className="ml-auto px-3 py-1"
          onClick={() => void handleSync()}
          disabled={syncing}
        >
          {syncing ? "Syncing…" : "Sync now"}
        </Button>
      </div>

      {error ? (
        <p
          role="alert"
          className="mx-auto mt-2 w-full max-w-7xl text-[10px] font-bold uppercase tracking-[0.06em] text-[#c7261b]"
        >
          {error}
        </p>
      ) : null}

      {result ? (
        <p
          role="status"
          className="mx-auto mt-2 w-full max-w-7xl text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
        >
          {resultLine(result)}
        </p>
      ) : null}
    </div>
  );
}
