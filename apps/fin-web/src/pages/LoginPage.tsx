import { useEffect, useState, type FormEvent } from "react";
import { Link, useLocation, useNavigate } from "react-router-dom";

import { api, describeError, type ErrorInfo } from "../lib/api";
import { useAuth } from "../lib/auth";
import { Button, ErrorBanner, TextField } from "../components/ui";

export function LoginPage() {
  const { signIn } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<ErrorInfo | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [registrationOpen, setRegistrationOpen] = useState<boolean | null>(null);

  useEffect(() => {
    let active = true;
    api
      .registrationStatus()
      .then((status) => {
        if (active) setRegistrationOpen(status.registration_open);
      })
      .catch(() => {
        if (active) setRegistrationOpen(null);
      });
    return () => {
      active = false;
    };
  }, []);

  const state = location.state as { from?: string; notice?: string } | null;
  const from = state?.from ?? "/";
  const notice = state?.notice;

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    if (!email.trim() || !password) {
      setError({ message: "Enter your email and password.", requestId: null });
      return;
    }
    setSubmitting(true);
    try {
      const result = await api.login({ email: email.trim(), password });
      await signIn(result.user);
      navigate(
        result.user.onboarding_completed === false ? "/onboarding" : from,
        { replace: true },
      );
    } catch (caught) {
      setError(describeError(caught));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div className="grid min-h-screen bg-white lg:grid-cols-2">
      <aside className="hidden flex-col justify-between bg-[#111] p-10 text-white lg:flex">
        <div>
          <p className="text-3xl font-black tracking-[-0.05em]">
            Fin<span className="text-[#e23b2e]">.</span>
          </p>
          <p className="mt-1 text-[10px] font-bold uppercase tracking-[0.2em] text-white/60">
            Personal ledger
          </p>
        </div>
        <div>
          <p className="text-[10px] font-bold uppercase tracking-[0.2em] text-[#ff8a7a]">
            Private finance
          </p>
          <h2 className="mt-3 text-5xl font-black uppercase leading-[0.92] tracking-[-0.05em]">
            Your money.
            <br />
            One signal.
          </h2>
          <p className="mt-6 max-w-sm text-sm leading-relaxed text-white/60">
            Accounts, transactions, budgets and reports in a private, self-hosted ledger.
          </p>
        </div>
        <p className="text-[10px] font-bold uppercase tracking-[0.16em] text-white/60">
          Self-hosted. No bank connections.
        </p>
      </aside>

      <main className="flex items-center justify-center px-5 py-10 lg:px-12">
        <div className="w-full max-w-sm">
          <p className="text-3xl font-black tracking-[-0.05em] lg:hidden">
            Fin<span className="text-[#e23b2e]">.</span>
          </p>
          <p className="mt-8 text-[10px] font-bold uppercase tracking-[0.2em] text-[#c7261b] lg:mt-0">
            Private ledger
          </p>
          <h1 className="mt-2 text-3xl font-black uppercase leading-none tracking-[-0.04em] text-[#111]">
            Sign in
          </h1>
          <p className="mt-2 text-sm leading-relaxed text-[#5f5f5f]">
            Your accounts, transactions and cashflow in one private place.
          </p>

          <div className="mt-6 border-2 border-[#111] bg-white p-5">
            {notice ? (
              <p
                role="status"
                className="mb-4 border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
              >
                {notice}
              </p>
            ) : null}

            <form className="space-y-4" onSubmit={handleSubmit}>
              <TextField
                label="Email"
                type="email"
                autoComplete="username"
                required
                value={email}
                onChange={(event) => setEmail(event.target.value)}
              />
              <TextField
                label="Password"
                type="password"
                autoComplete="current-password"
                required
                value={password}
                onChange={(event) => setPassword(event.target.value)}
              />
              <div className="flex justify-end">
                <Link
                  className="text-[10px] font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]"
                  to="/forgot-password"
                >
                  Forgot password?
                </Link>
              </div>
              <ErrorBanner message={error?.message ?? null} requestId={error?.requestId} />
              <Button type="submit" className="w-full" disabled={submitting}>
                {submitting ? "Signing in…" : "Sign in"}
              </Button>
            </form>
          </div>

          {registrationOpen === true ? (
            <p className="mt-4 text-center text-[11px] text-[#5f5f5f]">
              First time on this personal instance?{" "}
              <Link
                className="font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]"
                to="/register"
              >
                Create owner account
              </Link>
            </p>
          ) : registrationOpen === false ? (
            <p className="mt-4 text-center text-[10px] leading-relaxed text-[#5f5f5f]">
              Personal instance · registration is closed because the owner account already
              exists.
            </p>
          ) : null}
        </div>
      </main>
    </div>
  );
}
