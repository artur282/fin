import { useEffect, useRef, useState, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router-dom";

import { AuthLayout } from "../components/AuthLayout";
import { Button, ErrorBanner, Spinner, TextField } from "../components/ui";
import { api, describeError, type ErrorInfo } from "../lib/api";

const LINK_CLASS =
  "inline-flex min-h-6 items-center pointer-coarse:min-h-11 font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]";
const NOTICE_CLASS =
  "border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]";
const RESEND_NOTICE_FALLBACK =
  "If the account exists and is unverified, a verification link has been sent.";

type VerifyState = "verifying" | "verified" | "error" | "missing";

export function VerifyEmailPage() {
  const [searchParams] = useSearchParams();
  const token = (searchParams.get("token") ?? "").trim();
  const [state, setState] = useState<VerifyState>(() => (token ? "verifying" : "missing"));
  const [verifyError, setVerifyError] = useState<ErrorInfo | null>(null);
  const [email, setEmail] = useState("");
  const [resendError, setResendError] = useState<ErrorInfo | null>(null);
  const [resendNotice, setResendNotice] = useState<string | null>(null);
  const [resending, setResending] = useState(false);
  const startedToken = useRef<string | null>(null);

  useEffect(() => {
    if (startedToken.current === token) {
      return;
    }
    startedToken.current = token;
    if (!token) {
      setState("missing");
      setVerifyError(null);
      return;
    }
    setState("verifying");
    setVerifyError(null);
    void (async () => {
      try {
        await api.verifyEmail({ token });
        setState("verified");
      } catch (caught) {
        setVerifyError(describeError(caught));
        setState("error");
      }
    })();
  }, [token]);

  async function handleResend(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setResendError(null);
    setResendNotice(null);
    const trimmed = email.trim();
    if (!trimmed) {
      setResendError({ message: "Enter your email.", requestId: null });
      return;
    }
    setResending(true);
    try {
      const result = await api.resendVerificationEmail({ email: trimmed });
      setResendNotice(result.message || RESEND_NOTICE_FALLBACK);
    } catch (caught) {
      setResendError(describeError(caught));
    } finally {
      setResending(false);
    }
  }

  return (
    <AuthLayout
      eyebrow="Email verification"
      title="Verify email"
      description="Confirm the email address for your Fin account, then sign in."
      asideEyebrow="Private ledger"
      asideTitle={
        <>
          Confirm
          <br />
          your inbox.
        </>
      }
      asideDescription="Verification links expire and can be used once. If yours is gone, request a new one."
      footer={
        <p className="mt-4 text-center text-[11px] text-[#5f5f5f]">
          <Link className={LINK_CLASS} to="/login">
            Back to sign in
          </Link>
        </p>
      }
    >
      <div className="space-y-5">
        {state === "verifying" ? (
          <Spinner label="Verifying email" />
        ) : state === "verified" ? (
          <p role="status" className={NOTICE_CLASS}>
            Email verified. You can sign in now.
          </p>
        ) : (
          <>
            <ErrorBanner
              message={
                state === "missing"
                  ? "This verification link is missing a token."
                  : verifyError?.message ?? "Could not verify this email link."
              }
              requestId={state === "missing" ? null : verifyError?.requestId}
            />
            <form className="space-y-4 border-t-2 border-[#111] pt-4" onSubmit={handleResend}>
              <p className="text-xs leading-relaxed text-[#5f5f5f]">
                Need a new verification link? Enter your email and we will send one if the
                account exists and is still unverified.
              </p>
              <TextField
                label="Email"
                type="email"
                autoComplete="username"
                required
                value={email}
                onChange={(event) => setEmail(event.target.value)}
              />
              <ErrorBanner
                message={resendError?.message ?? null}
                requestId={resendError?.requestId}
              />
              {resendNotice ? (
                <p role="status" className={NOTICE_CLASS}>
                  {resendNotice}
                </p>
              ) : null}
              <Button type="submit" variant="secondary" className="w-full" disabled={resending}>
                {resending ? "Sending…" : "Resend verification email"}
              </Button>
            </form>
          </>
        )}
      </div>
    </AuthLayout>
  );
}
