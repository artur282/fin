import { useState, type FormEvent } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "react-router-dom";

import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  Spinner,
  TextField,
} from "../components/ui";
import { api, describeError } from "../lib/api";
import { useAuth } from "../lib/auth";
import { formatDateTime } from "../lib/format";
import { queryKeys, useDevices, useMe } from "../lib/queries";
import type { DataExport, Device } from "../lib/types";

const DELETE_CONFIRMATION = "DELETE";

/** Hand the export to the browser as a file without keeping a server URL around. */
function downloadExport(data: DataExport) {
  const blob = new Blob([JSON.stringify(data, null, 2)], { type: "application/json" });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = `fin-export-${data.exported_at.slice(0, 10)}.json`;
  document.body.appendChild(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
}

export function SettingsPage() {
  const { signOut } = useAuth();
  const navigate = useNavigate();
  const [deletePassword, setDeletePassword] = useState("");
  const [deleteConfirmation, setDeleteConfirmation] = useState("");
  const queryClient = useQueryClient();
  const meQuery = useMe();
  const devicesQuery = useDevices();

  const revokeMutation = useMutation({
    mutationFn: api.revokeDevice,
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.devices });
    },
  });

  const exportMutation = useMutation({
    mutationFn: api.exportData,
    onSuccess: (data) => {
      downloadExport(data);
    },
  });

  const deleteMutation = useMutation({
    mutationFn: api.deleteAccount,
    onSuccess: async () => {
      await signOut();
      navigate("/login");
    },
  });

  function handleRevoke(device: Device) {
    const confirmed = window.confirm(
      `Revoke "${device.name}"? Its tokens stop working immediately.`,
    );
    if (!confirmed) {
      return;
    }
    revokeMutation.mutate(device.id);
  }

  const user = meQuery.data;
  const devices = devicesQuery.data ?? [];
  const queryError = meQuery.error ?? devicesQuery.error ?? null;
  const queryErrorInfo = queryError ? describeError(queryError) : null;
  const mutationError =
    revokeMutation.error ?? exportMutation.error ?? deleteMutation.error ?? null;
  const mutationErrorInfo = mutationError ? describeError(mutationError) : null;

  function handleDelete(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (deleteConfirmation !== DELETE_CONFIRMATION) {
      return;
    }
    deleteMutation.mutate({ password: deletePassword, confirm: deleteConfirmation });
  }

  return (
    <>
      <PageHeader
        title="Settings"
        description="Your profile, devices and session. Only what the API supports is enabled."
      />

      {queryErrorInfo ? (
        <div className="mb-4">
          <ErrorBanner
            message={queryErrorInfo.message}
            requestId={queryErrorInfo.requestId}
          />
        </div>
      ) : null}

      {mutationErrorInfo ? (
        <div className="mb-4">
          <ErrorBanner
            message={mutationErrorInfo.message}
            requestId={mutationErrorInfo.requestId}
          />
        </div>
      ) : null}

      <div className="space-y-4">
        <Card title="Profile">
          {meQuery.isLoading ? (
            <Spinner label="Loading profile" />
          ) : user ? (
            <dl className="grid gap-4 sm:grid-cols-2">
              <div>
                <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                  Email
                </dt>
                <dd className="mt-1 break-all text-sm text-slate-900">{user.email}</dd>
              </div>
              <div>
                <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                  Base currency
                </dt>
                <dd className="mt-1 text-sm text-slate-900">{user.base_currency}</dd>
                <p className="mt-1 text-xs text-slate-500">
                  Changing the base currency is not available yet.
                </p>
              </div>
              <div>
                <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                  Member since
                </dt>
                <dd className="mt-1 text-sm text-slate-900">
                  {formatDateTime(user.created_at)}
                </dd>
              </div>
            </dl>
          ) : (
            <EmptyState title="Profile unavailable" description="The API returned no profile." />
          )}
        </Card>

        <Card
          title="Devices"
          description="Revoking a device invalidates its refresh tokens immediately."
        >
          {devicesQuery.isLoading ? (
            <Spinner label="Loading devices" />
          ) : devices.length === 0 ? (
            <EmptyState
              title="No devices"
              description="Devices appear here after a successful sign-in."
            />
          ) : (
            <ul className="divide-y divide-slate-100">
              {devices.map((device) => (
                <li
                  key={device.id}
                  className="flex flex-wrap items-center justify-between gap-3 py-3"
                >
                  <div className="min-w-0">
                    <p className="truncate text-sm font-medium text-slate-900">
                      {device.name}
                    </p>
                    <p className="mt-0.5 text-xs text-slate-500">
                      {device.platform} · Created {formatDateTime(device.created_at)} ·
                      Last seen {formatDateTime(device.last_seen_at)}
                    </p>
                    {device.revoked_at ? (
                      <p className="mt-0.5 text-xs text-amber-800">
                        Revoked {formatDateTime(device.revoked_at)}
                      </p>
                    ) : null}
                  </div>
                  <div className="flex items-center gap-2">
                    {device.revoked_at ? (
                      <Badge tone="warning">Revoked</Badge>
                    ) : (
                      <>
                        <Badge tone="success">Active</Badge>
                        <Button
                          variant="secondary"
                          onClick={() => handleRevoke(device)}
                          disabled={revokeMutation.isPending}
                        >
                          Revoke
                        </Button>
                      </>
                    )}
                  </div>
                </li>
              ))}
            </ul>
          )}
          <p className="mt-3 text-xs text-slate-500">
            The API does not identify which device made this request, so revoking the browser
            you are using may sign you out before your next refresh.
          </p>
        </Card>

        <Card title="Your data">
          <div className="space-y-4">
            <div>
              <Button
                variant="secondary"
                onClick={() => exportMutation.mutate()}
                disabled={exportMutation.isPending}
              >
                {exportMutation.isPending ? "Exporting" : "Export data"}
              </Button>
              <p className="mt-2 text-xs text-slate-500">
                Downloads a JSON file with your profile, accounts, categories, transactions,
                subscriptions, budgets and goals. It never includes passwords, tokens or
                provider keys.
              </p>
            </div>
            <form onSubmit={handleDelete} className="space-y-3 border-t-2 border-[#111] pt-4">
              <p className="text-sm text-slate-600">
                Deleting your account removes every account, transaction, device and provider
                we store for it. This cannot be undone.
              </p>
              <div className="grid gap-3 sm:grid-cols-2">
                <TextField
                  label="Password"
                  type="password"
                  autoComplete="current-password"
                  value={deletePassword}
                  onChange={(event) => setDeletePassword(event.target.value)}
                />
                <TextField
                  label={`Type ${DELETE_CONFIRMATION} to confirm`}
                  hint={`Type ${DELETE_CONFIRMATION} in capitals to enable deletion.`}
                  value={deleteConfirmation}
                  onChange={(event) => setDeleteConfirmation(event.target.value)}
                />
              </div>
              <Button
                type="submit"
                variant="danger"
                disabled={
                  deleteConfirmation !== DELETE_CONFIRMATION || deleteMutation.isPending
                }
              >
                {deleteMutation.isPending ? "Deleting" : "Delete all data"}
              </Button>
            </form>
          </div>
        </Card>

        <Card
          title="AI providers"
          description="Ask uses your own provider. Keys are encrypted on the server and never shown again."
        >
          <Link
            to="/settings/ai"
            className="inline-flex items-center justify-center border-2 border-[#111] bg-[#e23b2e] px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-white transition hover:bg-[#111] hover:text-white"
          >
            Manage AI providers
          </Link>
        </Card>

        <Card title="Session" description="Clear the in-memory access token and the refresh cookie.">
          <Button variant="danger" onClick={() => void signOut()}>
            Sign out
          </Button>
        </Card>
      </div>
    </>
  );
}
