import { useState, type FormEvent } from "react";

import { Button, ErrorBanner, TextField } from "./ui";
import { configureApiBaseUrl, setAccessToken } from "../lib/api";
import { useAuth } from "../lib/auth";
import {
  downloadBackup,
  nativeErrorMessage,
  nativeExportBackup,
  nativeLogin,
  nativeServerEmpty,
  nativeUpload,
  nativeUseServer,
  type NativeLogin,
} from "../lib/native";
import { resetLocalMode } from "../lib/offline";

/** The destructive step the user must confirm before local data is replaced. */
export const USE_SERVER_DATA_CONFIRMATION =
  "Replace the ledger on this device with the server data? This cannot be undone.";

type Stage = "idle" | "connecting" | "confirm";

/**
 * Connect a local profile to a server, from local Settings.
 *
 * The server must be empty for the upload path: the local outbox is pushed
 * first and only then does the profile switch to server mode, so no local row
 * is lost. A server that already has data is never overwritten silently; the
 * user confirms "Use server data" first. Any failure keeps the local profile
 * and its rows intact because the profile switch is a single native command.
 */
export function ConnectServerForm() {
  const { completeServerConnect } = useAuth();
  const [baseUrl, setBaseUrl] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [stage, setStage] = useState<Stage>("idle");
  const [pending, setPending] = useState<NativeLogin | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [backupNotice, setBackupNotice] = useState<string | null>(null);
  const [exporting, setExporting] = useState(false);

  const busy = stage === "connecting";

  /**
   * The destructive path clears the local ledger, so it offers a backup first.
   * A failed export reports its typed message and leaves the user in the same
   * confirmation, still able to cancel.
   */
  async function handleExportBackup() {
    setError(null);
    setBackupNotice(null);
    setExporting(true);
    try {
      const exported = await nativeExportBackup();
      downloadBackup(exported);
      setBackupNotice(
        `Download started for ${exported.fileName}. Check your browser downloads to confirm the file was saved.`,
      );
    } catch (caught) {
      setError(nativeErrorMessage(caught));
    } finally {
      setExporting(false);
    }
  }

  async function finishConnect(login: NativeLogin) {
    const url = baseUrl.trim();
    const profile = await nativeUseServer(url, login.tokens.access_token);
    configureApiBaseUrl(url);
    setAccessToken(login.tokens.access_token);
    setPassword("");
    resetLocalMode();
    if (login.credentialsNotice) {
      completeServerConnect(login.user, profile, login.credentialsNotice);
    } else {
      completeServerConnect(login.user, profile);
    }
  }

  async function handleConnect(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    if (!baseUrl.trim() || !email.trim() || !password) {
      setError("Enter the API URL, email and password.");
      return;
    }
    setStage("connecting");
    try {
      const url = baseUrl.trim();
      const login = await nativeLogin(url, email.trim(), password);
      const empty = await nativeServerEmpty(url, login.tokens.access_token);
      if (!empty) {
        setPending(login);
        setStage("confirm");
        return;
      }
      await nativeUpload(url, login.tokens.access_token);
      await finishConnect(login);
    } catch (caught) {
      setError(nativeErrorMessage(caught));
      setStage("idle");
    }
  }

  async function handleUseServerData() {
    if (pending === null) {
      return;
    }
    if (!window.confirm(USE_SERVER_DATA_CONFIRMATION)) {
      return;
    }
    setError(null);
    setStage("connecting");
    try {
      await finishConnect(pending);
    } catch (caught) {
      setError(nativeErrorMessage(caught));
      setStage("confirm");
    }
  }

  function cancel() {
    setPending(null);
    setError(null);
    setBackupNotice(null);
    setStage("idle");
  }

  if (stage === "confirm" && pending !== null) {
    return (
      <div className="space-y-3" data-testid="server-has-data">
        <p role="alert" className="border-2 border-[#b36b00] bg-[#fdf1de] px-3 py-2 text-[11px] font-semibold text-[#7a4a00]">
          {pending.user.email} already has data on that server. Fin never uploads into an
          account that already has transactions.
        </p>
        <p className="text-xs leading-relaxed text-slate-500">
          <strong>Use server data</strong> clears this device's ledger and downloads the server
          ledger instead. Export a backup first if you want a copy of this ledger. This cannot be
          undone.
        </p>
        <ErrorBanner message={error} />
        {backupNotice ? (
          <p
            role="status"
            className="border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[11px] font-semibold text-[#111]"
          >
            {backupNotice}
          </p>
        ) : null}
        <div className="flex flex-wrap gap-2">
          <Button
            type="button"
            variant="secondary"
            disabled={busy || exporting}
            onClick={() => void handleExportBackup()}
          >
            {exporting ? "Exporting…" : "Export backup"}
          </Button>
          <Button
            type="button"
            variant="danger"
            disabled={busy || exporting}
            onClick={() => void handleUseServerData()}
          >
            Use server data
          </Button>
          <Button type="button" variant="secondary" disabled={busy || exporting} onClick={cancel}>
            Cancel
          </Button>
        </div>
      </div>
    );
  }

  return (
    <form className="space-y-4" onSubmit={handleConnect}>
      <TextField
        label="API URL"
        type="url"
        placeholder="https://fin.example.com"
        hint="The Fin API origin. HTTPS is required outside loopback."
        value={baseUrl}
        onChange={(event) => setBaseUrl(event.target.value)}
      />
      <TextField
        label="Email"
        type="email"
        autoComplete="username"
        value={email}
        onChange={(event) => setEmail(event.target.value)}
      />
      <TextField
        label="Password"
        type="password"
        autoComplete="current-password"
        value={password}
        onChange={(event) => setPassword(event.target.value)}
      />
      <ErrorBanner message={error} />
      <Button type="submit" disabled={busy}>
        {busy ? "Connecting…" : "Connect"}
      </Button>
      <p className="text-[11px] leading-relaxed text-slate-500">
        The refresh token is stored in the OS keyring; the access token stays in memory for
        this session. If the keyring is unavailable the session stays in memory only and no
        plaintext credential is written.
      </p>
    </form>
  );
}