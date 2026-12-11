import { useState, type FormEvent } from "react";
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
      signIn(result.user);
      navigate(from, { replace: true });
    } catch (caught) {
      setError(describeError(caught));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div className="flex min-h-screen items-center justify-center bg-slate-50 px-4 py-10">
      <div className="w-full max-w-sm">
        <div className="mb-6 text-center">
          <p className="text-3xl font-bold tracking-tight text-teal-800">Fin</p>
          <h1 className="mt-3 text-xl font-semibold text-slate-900">Sign in</h1>
          <p className="mt-1 text-sm text-slate-600">
            Your accounts, transactions and cashflow in one private place.
          </p>
        </div>

        <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
          {notice ? (
            <p
              role="status"
              className="mb-4 rounded-md border border-teal-200 bg-teal-50 px-3 py-2 text-sm text-teal-800"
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
            <ErrorBanner message={error?.message ?? null} requestId={error?.requestId} />
            <Button type="submit" className="w-full" disabled={submitting}>
              {submitting ? "Signing in…" : "Sign in"}
            </Button>
          </form>
        </div>

        <p className="mt-4 text-center text-sm text-slate-600">
          No account yet?{" "}
          <Link className="font-medium text-teal-700 underline hover:text-teal-800" to="/register">
            Register
          </Link>
        </p>
        <p className="mt-2 text-center text-xs text-slate-500">
          Single-user instances keep registration closed once the first account exists.
        </p>
      </div>
    </div>
  );
}
