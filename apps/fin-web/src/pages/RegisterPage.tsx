import { useState, type FormEvent } from "react";
import { Link, useNavigate } from "react-router-dom";

import { api, describeError, type ErrorInfo } from "../lib/api";
import { useAuth } from "../lib/auth";
import { CURRENCY_OPTIONS } from "../lib/constants";
import { Button, ErrorBanner, SelectField, TextField } from "../components/ui";

export function RegisterPage() {
  const { signIn } = useAuth();
  const navigate = useNavigate();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [baseCurrency, setBaseCurrency] = useState<string>("EUR");
  const [error, setError] = useState<ErrorInfo | null>(null);
  const [submitting, setSubmitting] = useState(false);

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
    setSubmitting(true);
    try {
      const result = await api.register({
        email: email.trim(),
        password,
        base_currency: baseCurrency,
      });
      if (result.authenticated) {
        signIn(result.user);
        navigate("/", { replace: true });
      } else {
        navigate("/login", {
          replace: true,
          state: { notice: "Account created. Sign in to continue." },
        });
      }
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
          <h1 className="mt-3 text-xl font-semibold text-slate-900">Create an account</h1>
          <p className="mt-1 text-sm text-slate-600">
            Registration is a bootstrap path: the instance must have no users yet.
          </p>
        </div>

        <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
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
            <SelectField
              label="Base currency"
              value={baseCurrency}
              onChange={(event) => setBaseCurrency(event.target.value)}
              hint="Used for dashboard cashflow. Accounts keep their own currency."
            >
              {CURRENCY_OPTIONS.slice(0, 3).map((currency) => (
                <option key={currency} value={currency}>
                  {currency}
                </option>
              ))}
            </SelectField>
            <ErrorBanner message={error?.message ?? null} requestId={error?.requestId} />
            <Button type="submit" className="w-full" disabled={submitting}>
              {submitting ? "Creating account…" : "Create account"}
            </Button>
          </form>
        </div>

        <p className="mt-4 text-center text-sm text-slate-600">
          Already registered?{" "}
          <Link className="font-medium text-teal-700 underline hover:text-teal-800" to="/login">
            Sign in
          </Link>
        </p>
      </div>
    </div>
  );
}
