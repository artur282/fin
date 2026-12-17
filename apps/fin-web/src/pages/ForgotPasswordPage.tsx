import { useState, type FormEvent } from "react";
import { Link } from "react-router-dom";

import { AuthLayout } from "../components/AuthLayout";
import { Button, ErrorBanner, TextField } from "../components/ui";
import { api, describeError, type ErrorInfo } from "../lib/api";

const LINK_CLASS =
  "inline-flex min-h-6 items-center pointer-coarse:min-h-11 font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]";
const NOTICE_CLASS =
  "mb-4 border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]";

export function ForgotPasswordPage() {
  const [email, setEmail] = useState("");
  const [error, setError] = useState<ErrorInfo | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    setNotice(null);
    const trimmed = email.trim();
    if (!trimmed) {
      setError({ message: "Enter your email.", requestId: null });
      return;
    }
    setSubmitting(true);
    try {
      const result = await api.forgotPassword({ email: trimmed });
      setNotice(
        result.message || "If the email is registered, a password reset link has been sent.",
      );
    } catch (caught) {
      setError(describeError(caught));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <AuthLayout
      eyebrow="Password reset"
      title="Forgot password"
      description="Enter your email and we will send a reset link if it belongs to an account."
      asideEyebrow="Private ledger"
      asideTitle={
        <>
          Reset your
          <br />
          password.
        </>
      }
      asideDescription="Reset links expire and can be used once. Resetting your password signs out every device."
      footer={
        <p className="mt-4 text-center text-[11px] text-[#5f5f5f]">
          Remembered it?{" "}
          <Link className={LINK_CLASS} to="/login">
            Sign in
          </Link>
        </p>
      }
    >
      {notice ? (
        <p role="status" className={NOTICE_CLASS}>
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
        <ErrorBanner message={error?.message ?? null} requestId={error?.requestId} />
        <Button type="submit" className="w-full" disabled={submitting}>
          {submitting ? "Sending…" : "Send reset link"}
        </Button>
      </form>
    </AuthLayout>
  );
}
