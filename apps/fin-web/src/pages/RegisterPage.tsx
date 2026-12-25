import { useEffect, useState, type FormEvent } from "react";
import { Link, useNavigate } from "react-router-dom";

import { api, describeError, type ErrorInfo } from "../lib/api";
import { useAuth } from "../lib/auth";
import { Button, ErrorBanner, Spinner, TextField } from "../components/ui";
import { isValidCurrencyCode, normalizeCurrency } from "../lib/money";

const signInLinkClass =
  "inline-flex w-full items-center justify-center border-2 border-[#111] bg-[#c7261b] px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-white transition hover:bg-[#111]";

export function RegisterPage() {
  const { signIn } = useAuth();
  const navigate = useNavigate();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [baseCurrency, setBaseCurrency] = useState<string>("EUR");
  const [error, setError] = useState<ErrorInfo | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [registrationState, setRegistrationState] = useState<
    "checking" | "open" | "closed"
  >("checking");

  useEffect(() => {
    let active = true;
    api
      .registrationStatus()
      .then((status) => {
        if (active) {
          setRegistrationState(status.registration_open ? "open" : "closed");
        }
      })
      .catch(() => {
        // If the status probe fails, let the form try the server (which still enforces).
        if (active) setRegistrationState("open");
      });
    return () => {
      active = false;
    };
  }, []);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    if (!email.trim()) {
      setError({ message: "Enter your email.", requestId: null });
      return;
    }
    if (password.length < 8) {
      setError({ message: "Password must be at least 8 characters.", requestId: null });
      return;
    }
    const currency = normalizeCurrency(baseCurrency);
    if (!isValidCurrencyCode(currency)) {
      setError({
        message: "Enter a 3-10 character currency code.",
        requestId: null,
      });
      return;
    }
    setSubmitting(true);
    try {
      const result = await api.register({
        email: email.trim(),
        password,
        base_currency: currency,
      });
      if (result.authenticated) {
        signIn(result.user);
        navigate(result.user.onboarding_completed === false ? "/onboarding" : "/", {
          replace: true,
        });
      } else {
        navigate("/login", {
          replace: true,
          state: {
            notice:
              "Account created. Check your email for a verification link before signing in.",
          },
        });
      }
    } catch (caught) {
      setError(describeError(caught));
    } finally {
      setSubmitting(false);
    }
  }

  if (registrationState === "checking") {
    return (
      <div className="grid min-h-screen place-items-center bg-white px-5">
        <Spinner label="Checking registration" />
      </div>
    );
  }

  if (registrationState === "closed") {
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
              Personal instance
            </p>
            <h2 className="mt-3 text-5xl font-black uppercase leading-[0.92] tracking-[-0.05em]">
              Already
              <br />
              set up.
            </h2>
            <p className="mt-6 max-w-sm text-sm leading-relaxed text-white/60">
              Fin needs one owner account per personal instance. Registration stays closed once
              that account exists.
            </p>
          </div>
          <p className="text-[10px] font-bold uppercase tracking-[0.16em] text-white/60">
            Self-hosted. Private by default. No bank connections.
          </p>
        </aside>

        <main className="flex items-center justify-center px-5 py-10 lg:px-12">
          <div className="w-full max-w-sm">
            <p className="text-3xl font-black tracking-[-0.05em] lg:hidden">
              Fin<span className="text-[#e23b2e]">.</span>
            </p>
            <p className="mt-8 text-[10px] font-bold uppercase tracking-[0.2em] text-[#c7261b] lg:mt-0">
              Personal instance
            </p>
            <h1 className="mt-2 text-3xl font-black uppercase leading-none tracking-[-0.04em] text-[#111]">
              This instance is already set up
            </h1>
            <p className="mt-2 text-sm leading-relaxed text-[#5f5f5f]">
              Fin is a personal ledger with one owner account, so new registrations are closed.
              Sign in with the account that already owns this instance.
            </p>
            <div className="mt-6 border-2 border-[#111] bg-white p-5">
              <Link className={signInLinkClass} to="/login">
                Go to sign in
              </Link>
              <p className="mt-3 text-center text-[11px] text-[#5f5f5f]">
                Forgot the password?{" "}
                <Link
                  className="font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]"
                  to="/forgot-password"
                >
                  Reset it
                </Link>
              </p>
            </div>
          </div>
        </main>
      </div>
    );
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
            Bootstrap
          </p>
          <h2 className="mt-3 text-5xl font-black uppercase leading-[0.92] tracking-[-0.05em]">
            Start your
            <br />
            own ledger.
          </h2>
          <p className="mt-6 max-w-sm text-sm leading-relaxed text-white/60">
            A single-user instance keeps your data on a server you control. Registration is open
            only while the database has no users.
          </p>
        </div>
        <p className="text-[10px] font-bold uppercase tracking-[0.16em] text-white/60">
          Self-hosted. Private by default. No bank connections.
        </p>
      </aside>

      <main className="flex items-center justify-center px-5 py-10 lg:px-12">
        <div className="w-full max-w-sm">
          <p className="text-3xl font-black tracking-[-0.05em] lg:hidden">
            Fin<span className="text-[#e23b2e]">.</span>
          </p>
          <p className="mt-8 text-[10px] font-bold uppercase tracking-[0.2em] text-[#c7261b] lg:mt-0">
            One-time setup
          </p>
          <h1 className="mt-2 text-3xl font-black uppercase leading-none tracking-[-0.04em] text-[#111]">
            Create the owner account
          </h1>
          <p className="mt-2 text-sm leading-relaxed text-[#5f5f5f]">
            This personal instance only needs one owner account. Registration closes after this
            first account is created.
          </p>

          <div className="mt-6 border-2 border-[#111] bg-white p-5">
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
                autoComplete="new-password"
                required
                hint="At least 8 characters."
                value={password}
                onChange={(event) => setPassword(event.target.value)}
              />
              <TextField
                label="Default currency"
                maxLength={10}
                autoComplete="off"
                spellCheck={false}
                value={baseCurrency}
                onChange={(event) => setBaseCurrency(event.target.value.toUpperCase())}
                hint="3-10 character code, e.g. USD, USDC or EUR. Only a default for reports and new accounts; each expense can use another currency."
              />
              <ErrorBanner message={error?.message ?? null} requestId={error?.requestId} />
              <Button type="submit" className="w-full" disabled={submitting}>
                {submitting ? "Creating account…" : "Create account"}
              </Button>
            </form>
          </div>

          <p className="mt-4 text-center text-[11px] text-[#5f5f5f]">
            Already registered?{" "}
            <Link
              className="font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]"
              to="/login"
            >
              Sign in
            </Link>
          </p>
        </div>
      </main>
    </div>
  );
}
