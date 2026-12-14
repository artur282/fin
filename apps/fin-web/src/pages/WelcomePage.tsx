import { useState } from "react";
import { useNavigate, Navigate } from "react-router-dom";

import { Button, Spinner } from "../components/ui";
import { useAuth } from "../lib/auth";
import { nativeAvailable, nativeErrorMessage } from "../lib/native";

/**
 * First run on the desktop: no device profile exists yet, so the user picks a
 * mode. A plain browser never reaches this page and keeps the login page.
 */
export function WelcomePage() {
  const { status, useOnDevice } = useAuth();
  const navigate = useNavigate();
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (!nativeAvailable()) {
    return <Navigate to="/" replace />;
  }
  if (status === "loading") {
    return (
      <div className="flex min-h-screen items-center justify-center bg-white px-4">
        <div className="text-center">
          <p className="text-3xl font-black tracking-[-0.05em] text-[#111]">
            Fin<span className="text-[#e23b2e]">.</span>
          </p>
          <div className="mt-4 flex justify-center">
            <Spinner label="Opening Fin" />
          </div>
        </div>
      </div>
    );
  }
  if (status === "authenticated") {
    return <Navigate to="/" replace />;
  }

  async function handleUseOnDevice() {
    setError(null);
    setBusy(true);
    try {
      await useOnDevice();
      navigate("/", { replace: true });
    } catch (caught) {
      setError(nativeErrorMessage(caught));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="grid min-h-screen bg-white lg:grid-cols-2">
      <aside className="hidden flex-col justify-between bg-[#111] p-10 text-white lg:flex">
        <div>
          <p className="text-3xl font-black tracking-[-0.05em]">
            Fin<span className="text-[#e23b2e]">.</span>
          </p>
          <p className="mt-1 text-[9px] font-bold uppercase tracking-[0.2em] text-white/45">
            Personal ledger
          </p>
        </div>
        <div>
          <p className="text-[10px] font-bold uppercase tracking-[0.2em] text-[#e23b2e]">
            Local first
          </p>
          <h2 className="mt-3 text-5xl font-black uppercase leading-[0.92] tracking-[-0.05em]">
            Your money.
            <br />
            On this device.
          </h2>
          <p className="mt-6 max-w-sm text-sm leading-relaxed text-white/60">
            Fin works without a server. Connect one later if you want the same ledger on more
            than one device.
          </p>
        </div>
        <p className="text-[9px] font-bold uppercase tracking-[0.16em] text-white/40">
          No account required · no bank connections · no invented metrics
        </p>
      </aside>

      <main className="flex items-center justify-center px-5 py-10 lg:px-12">
        <div className="w-full max-w-sm">
          <p className="text-3xl font-black tracking-[-0.05em] lg:hidden">
            Fin<span className="text-[#e23b2e]">.</span>
          </p>
          <p className="mt-8 text-[10px] font-bold uppercase tracking-[0.2em] text-[#e23b2e] lg:mt-0">
            Welcome
          </p>
          <h1 className="mt-2 text-3xl font-black uppercase leading-none tracking-[-0.04em] text-[#111]">
            Choose how to use Fin
          </h1>
          <p className="mt-2 text-sm leading-relaxed text-[#5f5f5f]">
            Keep the ledger on this device, or sign in to a server you already run.
          </p>

          {error ? (
            <p
              role="alert"
              className="mt-4 border-2 border-[#e23b2e] bg-[#fbe4e2] px-3 py-2 text-[11px] font-semibold text-[#8f2018]"
            >
              {error}
            </p>
          ) : null}

          <div className="mt-6 space-y-3 border-2 border-[#111] bg-white p-5">
            <Button
              type="button"
              className="w-full"
              disabled={busy}
              onClick={() => void handleUseOnDevice()}
            >
              {busy ? "Preparing this device…" : "Use on this device"}
            </Button>
            <p className="text-[11px] leading-relaxed text-[#5f5f5f]">
              Starts a local ledger with a Cash account and a starter set of categories. No
              network, no account.
            </p>
            <div className="border-t border-[#d8d8d8] pt-3">
              <Button
                type="button"
                variant="secondary"
                className="w-full"
                onClick={() => navigate("/login")}
              >
                Connect to a server
              </Button>
              <p className="mt-2 text-[11px] leading-relaxed text-[#5f5f5f]">
                Use the Fin API you already run. You can also do this later in Settings.
              </p>
            </div>
          </div>
        </div>
      </main>
    </div>
  );
}