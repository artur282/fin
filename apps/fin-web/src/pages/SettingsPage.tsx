import { useId, useState, type ChangeEvent, type FormEvent } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "react-router-dom";

import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  SelectField,
  Spinner,
  TextField,
} from "../components/ui";
import { api, describeError, type ErrorInfo } from "../lib/api";
import { useAuth } from "../lib/auth";
import { MAX_FILE_BYTES, MAX_FILE_LABEL } from "../lib/constants";
import { downloadJsonFile } from "../lib/download";
import { formatDateTime } from "../lib/format";
import {
  DEFAULT_CURRENCY,
  isValidCurrencyCode,
  normalizeCurrency,
} from "../lib/money";
import {
  downloadBackup,
  nativeErrorMessage,
  nativeExportBackup,
  nativePreviewBackup,
  nativeRestoreBackup,
  nativeSetBaseCurrency,
  type NativeBackupCounts,
  type NativeBackupPreview,
} from "../lib/native";
import {
  LANGUAGES,
  normalizeLanguage,
  saveLocalOnboarding,
  type LanguageCode,
} from "../lib/onboarding";
import { queryKeys, useDevices, useMe } from "../lib/queries";
import type { DataExport, Device } from "../lib/types";
import { ConnectServerForm } from "../components/ConnectServerForm";
import { FxRatesCard } from "../components/FxRatesCard";

const DELETE_CONFIRMATION = "DELETE";

const SETUP_TOUR_LINK_CLASS =
  "inline-flex items-center justify-center border-2 border-[#111] bg-white px-3 py-1.5 text-[10px] font-bold uppercase tracking-[0.1em] text-[#111] transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white";

/** The destructive step the user must confirm before the ledger is replaced. */
export const RESTORE_LEDGER_CONFIRMATION =
  "Restore this backup over the ledger on this device? The current ledger, outbox and conflicts are replaced. This cannot be undone.";

/** What a backup file over the shared web file cap reports. */
const BACKUP_TOO_LARGE = `The backup file is larger than ${MAX_FILE_LABEL}.`;

/** The generic fallback when the resend endpoint omits its message. */
const RESEND_VERIFICATION_FALLBACK =
  "If the account exists and is unverified, a verification link has been sent.";

/** One line of entity counts for the restore preview. */
function describeBackupCounts(counts: NativeBackupCounts): string {
  return [
    `${counts.accounts} accounts`,
    `${counts.categories} categories`,
    `${counts.transactions} transactions`,
    `${counts.subscriptions} subscriptions`,
    `${counts.budgets} budgets`,
    `${counts.goals} goals`,
  ].join(" · ");
}

/** Hand the export to the browser as a file and return the file name it started. */
function downloadExport(data: DataExport): string {
  const fileName = `fin-export-${data.exported_at.slice(0, 10)}.json`;
  downloadJsonFile(fileName, data);
  return fileName;
}

/**
 * Settings is the server page in a browser or a server profile, and the local
 * page when the device profile is local: no device or export cards, because
 * those features need the API.
 */
export function SettingsPage() {
  const { mode, serverSessionExpired } = useAuth();
  if (mode === "local") {
    return <LocalSettings />;
  }
  if (serverSessionExpired) {
    return <FallbackSettings />;
  }
  return <ServerSettings />;
}

function ServerSettings() {
  const { signOut, credentialNotice } = useAuth();
  const navigate = useNavigate();
  const [deletePassword, setDeletePassword] = useState("");
  const [deleteConfirmation, setDeleteConfirmation] = useState("");
  const [exportNotice, setExportNotice] = useState<string | null>(null);
  const [verificationNotice, setVerificationNotice] = useState<string | null>(null);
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
      const fileName = downloadExport(data);
      setExportNotice(
        `Download started for ${fileName}. Check your browser downloads to confirm the file was saved.`,
      );
    },
  });

  const resendVerificationMutation = useMutation({
    mutationFn: api.resendVerificationEmail,
    onSuccess: (result) => {
      setVerificationNotice(result.message || RESEND_VERIFICATION_FALLBACK);
    },
    onError: () => {
      setVerificationNotice(null);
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
    revokeMutation.error ??
    exportMutation.error ??
    resendVerificationMutation.error ??
    deleteMutation.error ??
    null;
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

      {credentialNotice ? (
        <div className="mb-4">
          <p
            role="status"
            className="border-2 border-[#b36b00] bg-[#fdf1de] px-3 py-2 text-[11px] font-semibold text-[#7a4a00]"
          >
            {credentialNotice}
          </p>
        </div>
      ) : null}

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
            <>
              <dl className="grid gap-4 sm:grid-cols-2">
                <div>
                  <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                    Email
                  </dt>
                  <dd className="mt-1 break-all text-sm text-slate-900">{user.email}</dd>
                </div>
                <div>
                  <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                    Default currency
                  </dt>
                  <dd className="mt-1 text-sm text-slate-900">{user.base_currency}</dd>
                  <p className="mt-1 text-xs text-slate-500">
                    Change it in Preferences below.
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
              <div className="mt-4 space-y-2 border-t-2 border-[#111] pt-4">
                <div className="flex flex-wrap items-center gap-3">
                  <Button
                    variant="secondary"
                    onClick={() => {
                      setVerificationNotice(null);
                      resendVerificationMutation.mutate({ email: user.email });
                    }}
                    disabled={resendVerificationMutation.isPending}
                  >
                    {resendVerificationMutation.isPending
                      ? "Sending…"
                      : "Resend verification email"}
                  </Button>
                  <p className="text-xs text-slate-500">
                    Sends a new verification link if this server requires a verified email.
                  </p>
                </div>
                {verificationNotice ? (
                  <p
                    role="status"
                    className="border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-sm text-[#111]"
                  >
                    {verificationNotice}
                  </p>
                ) : null}
              </div>
            </>
          ) : (
            <EmptyState title="Profile unavailable" description="The API returned no profile." />
          )}
        </Card>

        <ServerPreferencesCard />

        <FxRatesCard baseCurrency={user?.base_currency} />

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
                      <p className="mt-0.5 text-xs text-[#7a4a00]">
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
                onClick={() => {
                  setExportNotice(null);
                  exportMutation.mutate();
                }}
                disabled={exportMutation.isPending}
              >
                {exportMutation.isPending ? "Exporting" : "Export data"}
              </Button>
              <p className="mt-2 text-xs text-slate-500">
                Downloads a JSON file with your profile, accounts, categories, transactions,
                subscriptions, budgets, goals and FX rates. It never includes passwords,
                tokens or provider keys.
              </p>
              {exportNotice ? (
                <p
                  role="status"
                  className="mt-2 border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[11px] font-semibold text-[#111]"
                >
                  {exportNotice}
                </p>
              ) : null}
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
            className="inline-flex items-center justify-center border-2 border-[#111] bg-[#c7261b] px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-white transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white"
          >
            Manage AI providers
          </Link>
        </Card>

        <Card
          title="Session"
          description="Clear the in-memory access token, the OS keyring session and the refresh cookie."
        >
          <Button variant="danger" onClick={() => void signOut()}>
            Sign out
          </Button>
        </Card>
      </div>
    </>
  );
}

/** Server-language and base-currency preferences saved through PATCH /v1/me. */
function ServerPreferencesCard() {
  const { user, updateUser } = useAuth();
  const queryClient = useQueryClient();
  const [language, setLanguage] = useState<LanguageCode>(() =>
    normalizeLanguage(user?.preferred_language),
  );
  const [currency, setCurrency] = useState(() =>
    normalizeCurrency(user?.base_currency ?? DEFAULT_CURRENCY),
  );
  const [error, setError] = useState<ErrorInfo | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  async function handleSave(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    setNotice(null);
    const code = normalizeCurrency(currency);
    if (!isValidCurrencyCode(code)) {
      setError({
        message: "Currency must be a 3-10 character uppercase code.",
        requestId: null,
      });
      return;
    }
    setSaving(true);
    try {
      const updated = await api.updateMe({
        preferred_language: language,
        base_currency: code,
      });
      updateUser(updated);
      setLanguage(normalizeLanguage(updated.preferred_language));
      setCurrency(normalizeCurrency(updated.base_currency));
      setNotice("Preferences saved.");
      void queryClient.invalidateQueries({ queryKey: queryKeys.me });
    } catch (caught) {
      setError(describeError(caught));
    } finally {
      setSaving(false);
    }
  }

  return (
    <Card
      title="Preferences"
      description="Language is used for the whole interface and AI answers; default currency is used for reports and new accounts. It is never fixed: each account or expense can use another currency."
      actions={
        <Link to="/onboarding" className={SETUP_TOUR_LINK_CLASS}>
          Run setup tour
        </Link>
      }
    >
      <form onSubmit={(event) => void handleSave(event)} className="space-y-4">
        <div className="grid gap-3 sm:grid-cols-2">
          <SelectField
            label="Preferred language"
            value={language}
            onChange={(event) => setLanguage(normalizeLanguage(event.target.value))}
            hint="Used for the whole interface and AI answers."
          >
            {LANGUAGES.map((option) => (
              <option key={option.value} value={option.value}>
                {option.label}
              </option>
            ))}
          </SelectField>
          <TextField
            label="Default currency"
            hint="3-10 character code, e.g. USD, EUR or USDC. Only a default; each expense can use another currency."
            value={currency}
            onChange={(event) => setCurrency(event.target.value)}
          />
        </div>
        <ErrorBanner message={error?.message ?? null} requestId={error?.requestId} />
        {notice ? (
          <p
            role="status"
            className="border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[11px] font-semibold text-[#111]"
          >
            {notice}
          </p>
        ) : null}
        <Button type="submit" variant="secondary" disabled={saving}>
          {saving ? "Saving…" : "Save preferences"}
        </Button>
      </form>
    </Card>
  );
}

function LocalSettings() {
  const { profile, applyProfile, signOut, user, updateUser } = useAuth();
  const [currency, setCurrency] = useState(profile?.baseCurrency ?? "EUR");
  const [currencyError, setCurrencyError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [language, setLanguage] = useState<LanguageCode>(() =>
    normalizeLanguage(user?.preferred_language),
  );
  const [languageNotice, setLanguageNotice] = useState<string | null>(null);
  const [languageError, setLanguageError] = useState<string | null>(null);

  function handleSaveLanguage(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setLanguageError(null);
    setLanguageNotice(null);
    if (!profile) {
      return;
    }
    saveLocalOnboarding(profile.profileId, { language });
    if (user) {
      updateUser({ ...user, preferred_language: language });
    }
    setLanguageNotice("Language saved.");
  }

  async function handleCurrency(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setCurrencyError(null);
    setSaving(true);
    try {
      const updated = await nativeSetBaseCurrency(currency.trim());
      applyProfile(updated);
    } catch (caught) {
      setCurrencyError(nativeErrorMessage(caught));
    } finally {
      setSaving(false);
    }
  }

  return (
    <>
      <PageHeader
        title="Settings"
        description="This ledger lives on this device. A server is optional and only adds sync."
      />
      <div className="space-y-4">
        <Card
          title="Local profile"
          description="A device-only identity: no token, no account, no network."
          actions={
            <Link to="/onboarding" className={SETUP_TOUR_LINK_CLASS}>
              Run setup tour
            </Link>
          }
        >
          {profile ? (
            <>
              <dl className="grid gap-4 sm:grid-cols-3">
                <div>
                  <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                    Mode
                  </dt>
                  <dd className="mt-1 text-sm text-slate-900">Local</dd>
                </div>
                <div>
                  <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                    Profile
                  </dt>
                  <dd className="mt-1 break-all text-sm text-slate-900">{profile.profileId}</dd>
                </div>
                <div>
                  <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                    Created
                  </dt>
                  <dd className="mt-1 text-sm text-slate-900">
                    {formatDateTime(profile.createdAt)}
                  </dd>
                </div>
              </dl>
              <form
                onSubmit={handleSaveLanguage}
                className="mt-4 space-y-3 border-t-2 border-[#111] pt-4"
              >
                <SelectField
                  label="Preferred language"
                  hint="Used for the whole interface and AI answers."
                  value={language}
                  onChange={(event) =>
                    setLanguage(normalizeLanguage(event.target.value))
                  }
                >
                  {LANGUAGES.map((option) => (
                    <option key={option.value} value={option.value}>
                      {option.label}
                    </option>
                  ))}
                </SelectField>
                {languageError ? <ErrorBanner message={languageError} /> : null}
                {languageNotice ? (
                  <p
                    role="status"
                    className="border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[11px] font-semibold text-[#111]"
                  >
                    {languageNotice}
                  </p>
                ) : null}
                <Button type="submit" variant="secondary">
                  Save language
                </Button>
              </form>
              <form
                onSubmit={handleCurrency}
                className="mt-4 space-y-3 border-t-2 border-[#111] pt-4"
              >
                <TextField
                  label="Default currency"
                  hint="Used for reports and new accounts. Each account or expense can use another currency; add FX rates below to convert them."
                  value={currency}
                  onChange={(event) => setCurrency(event.target.value)}
                />
                <ErrorBanner message={currencyError} />
                <Button type="submit" variant="secondary" disabled={saving}>
                  {saving ? "Saving…" : "Save default currency"}
                </Button>
              </form>
            </>
          ) : (
            <Spinner label="Loading local profile" />
          )}
        </Card>

        <Card
          title="AI providers"
          description="Ask uses your own provider. The API key is stored in the OS keyring on this device and never shown again."
        >
          <Link
            to="/settings/ai"
            className="inline-flex items-center justify-center border-2 border-[#111] bg-[#c7261b] px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-white transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white"
          >
            Manage AI providers
          </Link>
        </Card>

        <FxRatesCard baseCurrency={profile?.baseCurrency} />

        <BackupCard />

        <Card
          title="Connect to a server"
          description="Upload this ledger into an empty server account, or use the server ledger instead."
        >
          <ConnectServerForm />
        </Card>

        <Card
          title="Session"
          description="Signing out returns to the welcome screen. Nothing on this device is deleted."
        >
          <Button variant="danger" onClick={() => void signOut()}>
            Sign out
          </Button>
        </Card>
      </div>
    </>
  );
}

/**
 * Local backup and restore: the only way to recover a device-only ledger.
 *
 * The backup is plaintext JSON, so the card says so. A restore replaces the
 * ledger, clears the outbox and conflicts, and re-queues one create per row for
 * the next server connection; the confirmation states that before the command
 * runs.
 */
function BackupCard() {
  const { applyProfile } = useAuth();
  const inputId = useId();
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [exportPassphrase, setExportPassphrase] = useState("");
  const [restorePassphrase, setRestorePassphrase] = useState("");
  const [preview, setPreview] = useState<{
    fileName: string;
    contents: string;
    passphrase: string;
    preview: NativeBackupPreview;
  } | null>(null);

  async function handleExport() {
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      const passphrase = exportPassphrase;
      const exported = await nativeExportBackup(passphrase);
      downloadBackup(exported);
      setNotice(
        passphrase !== ""
          ? `Download started for ${exported.fileName}. The file is encrypted; if you lose the passphrase it cannot be recovered.`
          : `Download started for ${exported.fileName}. The file is plaintext: keep it somewhere safe.`,
      );
    } catch (caught) {
      setError(nativeErrorMessage(caught));
    } finally {
      setBusy(false);
    }
  }

  async function handleSelect(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    // Clearing the value lets the user pick the same file again after an error.
    event.target.value = "";
    if (!file) {
      return;
    }
    setError(null);
    setNotice(null);
    setPreview(null);
    if (file.size > MAX_FILE_BYTES) {
      setError(BACKUP_TOO_LARGE);
      return;
    }
    setBusy(true);
    try {
      const contents = await file.text();
      const passphrase = restorePassphrase;
      const validated = await nativePreviewBackup(contents, passphrase);
      setPreview({ fileName: file.name, contents, passphrase, preview: validated });
    } catch (caught) {
      setError(nativeErrorMessage(caught));
    } finally {
      setBusy(false);
    }
  }

  async function handleRestore() {
    if (!preview) {
      return;
    }
    if (!window.confirm(RESTORE_LEDGER_CONFIRMATION)) {
      return;
    }
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      const report = await nativeRestoreBackup(preview.contents, preview.passphrase);
      applyProfile(report.profile);
      setPreview(null);
      setNotice(`Restored the ledger from ${preview.fileName}.`);
    } catch (caught) {
      setError(nativeErrorMessage(caught));
    } finally {
      setBusy(false);
    }
  }

  function cancel() {
    setError(null);
    setNotice(null);
    setPreview(null);
  }

  return (
    <Card
      title="Backup"
      description={`Copy this ledger to a JSON file, or replace it with a backup (up to ${MAX_FILE_LABEL}). Leave the passphrase empty for a plaintext v1 file, or set one to encrypt it as v2 (AES-256-GCM). A lost passphrase cannot be recovered.`}
    >
      <div className="space-y-3">
        <div className="grid gap-3 sm:grid-cols-2">
          <TextField
            label="Export passphrase (optional)"
            type="password"
            autoComplete="new-password"
            placeholder="Leave empty for plaintext v1"
            hint="Set one to encrypt the backup as v2 (AES-256-GCM). If you lose it, the backup cannot be recovered."
            value={exportPassphrase}
            onChange={(event) => setExportPassphrase(event.target.value)}
          />
          <TextField
            label="Restore passphrase (optional)"
            type="password"
            autoComplete="off"
            placeholder="Only for encrypted v2 files"
            hint="The passphrase is not stored. Encrypted backups need it to restore."
            value={restorePassphrase}
            onChange={(event) => setRestorePassphrase(event.target.value)}
          />
        </div>
        <div className="flex flex-wrap items-end gap-4">
          <Button variant="secondary" onClick={() => void handleExport()} disabled={busy}>
            {busy ? "Working…" : "Export backup"}
          </Button>
          <div className="min-w-0 space-y-1.5">
            <label
              htmlFor={inputId}
              className="block text-[10px] font-bold uppercase tracking-[0.14em] text-[#111]"
            >
              Restore backup
            </label>
            <input
              id={inputId}
              type="file"
              accept="application/json,.json"
              disabled={busy}
              onChange={(event) => void handleSelect(event)}
              className="block w-full text-xs text-[#111] file:mr-3 file:cursor-pointer file:border-2 file:border-[#111] file:bg-white file:px-3 file:py-1.5 file:text-[10px] file:font-bold file:uppercase file:tracking-[0.12em] file:text-[#111]"
            />
          </div>
        </div>
        <p className="text-xs leading-relaxed text-slate-500">
          Restoring replaces the ledger, clears the outbox and conflicts, and queues one
          create per row for the next server connection.
        </p>
        <ErrorBanner message={error} />
        {notice ? (
          <p role="status" className="border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-sm text-[#111]">
            {notice}
          </p>
        ) : null}
        {preview ? (
          <div className="space-y-3 border-t-2 border-[#111] pt-4" data-testid="backup-preview">
            <p className="text-sm text-[#111]">
              <strong className="break-all">{preview.fileName}</strong> exported on{" "}
              {preview.preview.exportedAt} with Fin {preview.preview.appVersion}. Base
              currency {preview.preview.baseCurrency}.
            </p>
            <p className="text-sm text-[#111]">
              {preview.preview.encrypted ? "The file is encrypted." : "The file is plaintext."}
            </p>
            <p className="text-sm text-[#111]">{describeBackupCounts(preview.preview.counts)}</p>
            <div className="flex flex-wrap gap-2">
              <Button variant="danger" disabled={busy} onClick={() => void handleRestore()}>
                Restore ledger
              </Button>
              <Button variant="secondary" disabled={busy} onClick={cancel}>
                Cancel
              </Button>
            </div>
          </div>
        ) : null}
      </div>
    </Card>
  );
}

/**
 * Settings for a server profile whose session did not survive: the app is
 * showing the device copy, so the server cards (profile, devices, export) have
 * no session to read. The connect form is the action that resumes sync.
 */
function FallbackSettings() {
  const { signOut, credentialNotice } = useAuth();

  return (
    <>
      <PageHeader
        title="Settings"
        description="The server session is not restored. Fin is showing the copy saved on this device."
      />
      <div className="space-y-4">
        <Card title="Server session not restored">
          <p role="status" className="text-sm leading-relaxed text-slate-700">
            Fin could not restore your server session, so it is showing the copy saved on this
            device. Your data is unchanged. Connect to the server to resume sync.
          </p>
          {credentialNotice ? (
            <p
              role="status"
              className="mt-3 border-2 border-[#b36b00] bg-[#fdf1de] px-3 py-2 text-[11px] font-semibold text-[#7a4a00]"
            >
              {credentialNotice}
            </p>
          ) : null}
        </Card>

        <Card
          title="Connect to a server"
          description="Sign in again to resume sync. The device copy is kept until the session is restored."
        >
          <ConnectServerForm />
        </Card>

        <Card
          title="Session"
          description="Leave the device copy and return to the login page. Nothing on this device is deleted."
        >
          <Button variant="danger" onClick={() => void signOut()}>
            Sign out
          </Button>
        </Card>
      </div>
    </>
  );
}
