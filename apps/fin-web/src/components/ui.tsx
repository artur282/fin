import { useId } from "react";
import type {
  ButtonHTMLAttributes,
  InputHTMLAttributes,
  ReactNode,
  SelectHTMLAttributes,
  TextareaHTMLAttributes,
} from "react";

type ButtonVariant = "primary" | "secondary" | "danger" | "ghost";

const BUTTON_BASE =
  "inline-flex items-center justify-center gap-2 rounded-none border-2 px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] transition pointer-coarse:min-h-11 disabled:cursor-not-allowed";

const BUTTON_VARIANTS: Record<ButtonVariant, string> = {
  primary:
    "border-[#111] bg-[#c7261b] text-white hover:bg-[#111] hover:text-white active:bg-[#111] active:text-white disabled:border-[#d4d4d4] disabled:bg-[#f4f4f4] disabled:text-[#8a8a8a]",
  secondary:
    "border-[#111] bg-white text-[#111] hover:bg-[#111] hover:text-white active:bg-[#111] active:text-white disabled:border-[#d4d4d4] disabled:bg-[#f4f4f4] disabled:text-[#8a8a8a]",
  danger:
    "border-[#111] bg-[#111] text-white hover:border-[#c7261b] hover:bg-[#c7261b] active:border-[#c7261b] active:bg-[#c7261b] disabled:border-[#d4d4d4] disabled:bg-[#f4f4f4] disabled:text-[#8a8a8a]",
  ghost:
    "border-transparent bg-transparent text-[#111] hover:border-[#111] active:bg-[#f4f4f4] disabled:text-[#8a8a8a]",
};

export function Button({
  variant = "primary",
  className = "",
  type = "button",
  ...props
}: ButtonHTMLAttributes<HTMLButtonElement> & { variant?: ButtonVariant }) {
  return (
    <button
      type={type}
      className={[BUTTON_BASE, BUTTON_VARIANTS[variant], className].join(" ")}
      {...props}
    />
  );
}

const LABEL_CLASS = "block text-[10px] font-bold uppercase tracking-[0.14em] text-[#111]";
const HINT_CLASS = "text-xs leading-relaxed text-[#5f5f5f]";
const ERROR_CLASS = "text-xs font-bold uppercase tracking-[0.06em] text-[#c7261b]";
const INPUT_CLASS =
  "block w-full rounded-none border-2 border-[#111] bg-white px-3 py-2 text-base text-[#111] placeholder:text-[#6b6b6b] focus:outline-none focus:ring-2 focus:ring-[#e23b2e] focus:ring-offset-0 pointer-coarse:min-h-11 disabled:cursor-not-allowed disabled:bg-[#f4f4f4]";

interface FieldExtras {
  label: string;
  hint?: string;
  error?: string;
}

export function TextField({
  label,
  hint,
  error,
  id,
  className = "",
  ...props
}: InputHTMLAttributes<HTMLInputElement> & FieldExtras) {
  const generatedId = useId();
  const fieldId = id ?? generatedId;
  const descriptionId = fieldId + "-description";
  return (
    <div className="space-y-1.5">
      <label htmlFor={fieldId} className={LABEL_CLASS}>
        {label}
      </label>
      <input
        id={fieldId}
        className={[INPUT_CLASS, error ? "border-[#c7261b]" : "", className].join(" ")}
        aria-invalid={error ? true : undefined}
        aria-describedby={hint || error ? descriptionId : undefined}
        {...props}
      />
      {error ? (
        <p id={descriptionId} className={ERROR_CLASS} role="alert">
          {error}
        </p>
      ) : hint ? (
        <p id={descriptionId} className={HINT_CLASS}>
          {hint}
        </p>
      ) : null}
    </div>
  );
}

export function TextAreaField({
  label,
  hint,
  error,
  id,
  className = "",
  ...props
}: TextareaHTMLAttributes<HTMLTextAreaElement> & FieldExtras) {
  const generatedId = useId();
  const fieldId = id ?? generatedId;
  const descriptionId = fieldId + "-description";
  return (
    <div className="space-y-1.5">
      <label htmlFor={fieldId} className={LABEL_CLASS}>
        {label}
      </label>
      <textarea
        id={fieldId}
        className={[INPUT_CLASS, error ? "border-[#c7261b]" : "", className].join(" ")}
        aria-invalid={error ? true : undefined}
        aria-describedby={hint || error ? descriptionId : undefined}
        {...props}
      />
      {error ? (
        <p id={descriptionId} className={ERROR_CLASS} role="alert">
          {error}
        </p>
      ) : hint ? (
        <p id={descriptionId} className={HINT_CLASS}>
          {hint}
        </p>
      ) : null}
    </div>
  );
}

export function SelectField({
  label,
  hint,
  error,
  id,
  className = "",
  children,
  ...props
}: SelectHTMLAttributes<HTMLSelectElement> & FieldExtras) {
  const generatedId = useId();
  const fieldId = id ?? generatedId;
  const descriptionId = fieldId + "-description";
  return (
    <div className="space-y-1.5">
      <label htmlFor={fieldId} className={LABEL_CLASS}>
        {label}
      </label>
      <select
        id={fieldId}
        className={[INPUT_CLASS, error ? "border-[#c7261b]" : "", className].join(" ")}
        aria-invalid={error ? true : undefined}
        aria-describedby={hint || error ? descriptionId : undefined}
        {...props}
      >
        {children}
      </select>
      {error ? (
        <p id={descriptionId} className={ERROR_CLASS} role="alert">
          {error}
        </p>
      ) : hint ? (
        <p id={descriptionId} className={HINT_CLASS}>
          {hint}
        </p>
      ) : null}
    </div>
  );
}

export function Card({
  title,
  description,
  actions,
  children,
  className = "",
}: {
  title?: ReactNode;
  description?: ReactNode;
  actions?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section className={["min-w-0 rounded-none border-2 border-[#111] bg-white p-4 sm:p-5", className].join(" ")}>
      {title || actions ? (
        <div className="mb-4 flex flex-wrap items-start justify-between gap-2">
          <div className="min-w-0">
            {title ? <h2 className="text-sm font-bold tracking-tight text-[#111]">{title}</h2> : null}
            {description ? <p className="mt-1 text-xs text-[#5f5f5f]">{description}</p> : null}
          </div>
          {actions}
        </div>
      ) : null}
      {children}
    </section>
  );
}

export function EmptyState({
  title,
  description,
  action,
}: {
  title: string;
  description?: string;
  action?: ReactNode;
}) {
  return (
    <div className="rounded-none border-2 border-dashed border-[#111] bg-white px-6 py-10 text-center">
      <p className="text-[11px] font-bold uppercase tracking-[0.12em] text-[#111]">{title}</p>
      {description ? (
        <p className="mx-auto mt-2 max-w-md text-xs leading-relaxed text-[#5f5f5f]">{description}</p>
      ) : null}
      {action ? <div className="mt-4 flex justify-center">{action}</div> : null}
    </div>
  );
}

export function ErrorBanner({
  message,
  requestId,
}: {
  message: string | null;
  requestId?: string | null;
}) {
  if (!message) {
    return null;
  }
  return (
    <div
      role="alert"
      className="rounded-none border-2 border-[#c7261b] bg-[#fff1ef] px-3 py-2 text-sm text-[#111]"
    >
      <p>{message}</p>
      {requestId ? (
        <p className="mt-1 text-[10px] text-[#c7261b]">
          Request ID: <code className="break-all font-mono">{requestId}</code>
        </p>
      ) : null}
    </div>
  );
}

export function Spinner({ label = "Loading" }: { label?: string }) {
  return (
    <div className="flex items-center gap-2 text-[10px] font-bold uppercase tracking-[0.12em] text-[#5f5f5f]" role="status">
      <span
        aria-hidden="true"
        className="h-4 w-4 animate-spin rounded-full border-2 border-[#111] border-t-[#e23b2e]"
      />
      <span>{label}</span>
    </div>
  );
}

export function Badge({
  tone = "neutral",
  children,
}: {
  tone?: "neutral" | "warning" | "success" | "danger";
  children: ReactNode;
}) {
  const tones = {
    neutral: "border-[#111] bg-white text-[#111]",
    warning: "border-[#b36b00] bg-[#f7e9cf] text-[#7a4a00]",
    success: "border-[#0a6b3d] bg-[#e2f0e7] text-[#0a6b3d]",
    danger: "border-[#c7261b] bg-[#fff1ef] text-[#c7261b]",
  } as const;
  return (
    <span
      className={[
        "inline-flex items-center rounded-none border-2 px-2 py-0.5 text-[10px] font-bold uppercase tracking-[0.08em]",
        tones[tone],
      ].join(" ")}
    >
      {children}
    </span>
  );
}

export function PageHeader({
  title,
  description,
  actions,
}: {
  title: string;
  description?: string;
  actions?: ReactNode;
}) {
  return (
    <div className="mb-6 flex flex-wrap items-end justify-between gap-3">
      <div className="min-w-0 basis-full sm:basis-0 sm:flex-1">
        <h1 className="text-3xl font-black uppercase leading-none tracking-[-0.04em] text-[#111]">
          {title}
        </h1>
        {description ? (
          <p className="mt-2 max-w-2xl text-sm leading-relaxed text-[#5f5f5f]">{description}</p>
        ) : null}
      </div>
      {actions}
    </div>
  );
}
