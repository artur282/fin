import { useCallback, useEffect, useState } from "react";

import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  Spinner,
} from "../components/ui";
import { formatDateTime } from "../lib/format";
import {
  nativeAvailable,
  nativeConflicts,
  nativeErrorMessage,
  nativeResolveConflict,
  type NativeConflict,
} from "../lib/native";

const DESCRIPTION =
  "Every conflict is a local change the server rejected because the row moved on. The server version wins: resolving a conflict discards the local edit and keeps the server value.";

export function ConflictsPage() {
  const available = nativeAvailable();
  const [conflicts, setConflicts] = useState<NativeConflict[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [resolving, setResolving] = useState<string | null>(null);

  const refresh = useCallback(async () => {
    try {
      setConflicts(await nativeConflicts());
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
    return (
      <>
        <PageHeader title="Conflicts" description={DESCRIPTION} />
        <EmptyState
          title="Desktop only"
          description="Conflict review is only available in the desktop app, where the offline store records the local edits the server rejected."
        />
      </>
    );
  }

  async function handleResolve(mutationId: string) {
    setResolving(mutationId);
    setError(null);
    try {
      await nativeResolveConflict(mutationId);
      await refresh();
    } catch (failure) {
      setError(nativeErrorMessage(failure));
    } finally {
      setResolving(null);
    }
  }

  return (
    <>
      <PageHeader title="Conflicts" description={DESCRIPTION} />

      {error ? (
        <div className="mb-4">
          <ErrorBanner message={error} />
        </div>
      ) : null}

      <Card
        title="Rejected local changes"
        description="Oldest first. The server row is already stored locally, so resolving keeps the server value."
      >
        {conflicts === null ? (
          loading ? (
            <Spinner label="Loading conflicts" />
          ) : null
        ) : conflicts.length === 0 ? (
          <EmptyState
            title="No pending conflicts"
            description="Every local change the server saw was accepted or is still queued. New conflicts appear here after a sync."
          />
        ) : (
          <ul className="grid gap-3">
            {conflicts.map((conflict) => (
              <li key={conflict.mutationId} className="border-2 border-[#111] p-4">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div className="min-w-0">
                    <p className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#5f5f5f]">
                      Entity
                    </p>
                    <p className="text-sm font-semibold text-[#111]">{conflict.entity}</p>
                    <p className="mt-1 break-all font-mono text-[10px] text-[#5f5f5f]">
                      {conflict.entityId}
                    </p>
                  </div>
                  <Badge tone="danger">{conflict.op}</Badge>
                </div>

                <dl className="mt-3 grid gap-2 text-xs text-[#5f5f5f] sm:grid-cols-2">
                  <div>
                    <dt className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#111]">
                      Reason
                    </dt>
                    <dd>{conflict.reason}</dd>
                  </div>
                  <div>
                    <dt className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#111]">
                      Version
                    </dt>
                    <dd>
                      {"Base " +
                        conflict.baseVersion +
                        " · Server " +
                        (conflict.serverVersion ?? "unknown")}
                    </dd>
                  </div>
                  <div>
                    <dt className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#111]">
                      Created
                    </dt>
                    <dd>{formatDateTime(conflict.createdAt)}</dd>
                  </div>
                </dl>

                <div className="mt-3 flex flex-wrap items-center gap-3">
                  <Button
                    variant="secondary"
                    onClick={() => void handleResolve(conflict.mutationId)}
                    disabled={resolving !== null}
                  >
                    {resolving === conflict.mutationId ? "Resolving…" : "Resolve"}
                  </Button>
                  <p className="text-[10px] text-[#5f5f5f]">
                    Keeps the server value and drops this local edit.
                  </p>
                </div>
              </li>
            ))}
          </ul>
        )}
      </Card>
    </>
  );
}
