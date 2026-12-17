import { useState, type FormEvent } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";

import { AuthLayout } from "../components/AuthLayout";
import { Button, ErrorBanner, TextField } from "../components/ui";
import { api, describeError, setAccessToken, type ErrorInfo } from "../lib/api";
import { PASSWORD_MAX_LENGTH, PASSWORD_MIN_LENGTH } from "../lib/constants";

const LINK_CLASS =
  "inline-flex min-h-6 items-center pointer-coarse:min-h-11 font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]";

export function ResetPasswordPage() {
  const [searchParams] = useSearchParams();
  const token = (searchParams.get("token") ?? "").trim();
  const navigate = useNavigate();
  const [newPassword, setNewPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");
  const [error, setError] = useState<ErrorInfo | null>(null);
  const [submitting, setSubmitting] = useState(false);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    if (newPassword.length < PASSWORD_MIN_LENGTH) {
      setError({
        message: `Password must be at least ${PASSWORD_MIN_LENGTH} characters.`,
        requestId: null,
      });
      return;
    }
    if (newPassword.length > PASSWORD_MAX_LENGTH) {
      setError({
        message: `Password must be at most ${PASSWORD_MAX_LENGTH} characters.`,
        requestId: null,
      });
      return;
    }
    if (newPassword !== confirmPassword) {
      setError({ message: "Passwords do not match.", requestId: null });
      return;
    }
    setSubmitting(true);
    try {
      await api.resetPassword({ token, new_password: newPassword });
      setAccessToken(null);
      navigate("/login", {
        replace: true,
        state: { notice: "Password reset. Sign in with your new password." },
      });
    } catch (caught) {
      setError(describeError(caught));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <AuthLayout
      eyebrow="Password reset"
      title="Reset password"
      description="Choose a new password for your account. Resetting signs out every device."
      asideEyebrow="Private ledger"
      asideTitle={
        <>
          A new key.
          <br />
          Same ledger.
        </>
      }
      asideDescription="Reset links expire and are single use. Your data stays on the server you control."
      footer={
        <div className="mt-4 space-y-2 text-center text-[11px] text-[#5f5f5f]">
          <p>
            Need a new link?{" "}
            <Link className={LINK_CLASS} to="/forgot-password">
              Request a new reset link
            </Link>
          </p>
          <p>
            <Link className={LINK_CLASS} to="/login">
              Back to sign in
            </Link>
          </p>
        </div>
      }
    >
      {!token ? (
        <ErrorBanner message="This reset link is missing a token. Request a new password reset." />
      ) : (
        <form className="space-y-4" onSubmit={handleSubmit}>
          <TextField
            label="New password"
            type="password"
            autoComplete="new-password"
            required
            hint={`Between ${PASSWORD_MIN_LENGTH} and ${PASSWORD_MAX_LENGTH} characters.`}
            value={newPassword}
            onChange={(event) => setNewPassword(event.target.value)}
          />
          <TextField
            label="Confirm password"
            type="password"
            autoComplete="new-password"
            required
            value={confirmPassword}
            onChange={(event) => setConfirmPassword(event.target.value)}
          />
          <ErrorBanner message={error?.message ?? null} requestId={error?.requestId} />
          <Button type="submit" className="w-full" disabled={submitting}>
            {submitting ? "Resetting…" : "Reset password"}
          </Button>
        </form>
      )}
    </AuthLayout>
  );
}
