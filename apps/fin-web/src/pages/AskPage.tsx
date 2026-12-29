import {
  useEffect,
  useRef,
  useState,
  type ChangeEvent,
  type FormEvent,
  type KeyboardEvent,
  type RefObject,
} from "react";
import { Link } from "react-router-dom";
import { useQuery, useQueryClient } from "@tanstack/react-query";

import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  Spinner,
} from "../components/ui";
import { api, describeError, type ErrorInfo } from "../lib/api";
import { formatTokenUsage, providerLabel } from "../lib/ai";
import {
  ASK_ATTACHMENT_ACCEPT,
  MAX_ASK_ATTACHMENTS,
  askAttachmentError,
  cameraErrorMessage,
  cameraSupported,
  captureCameraFrame,
  readAskAttachment,
  type SelectedAskAttachment,
} from "../lib/askAttachments";
import { formatDate } from "../lib/format";
import { t } from "../lib/i18n";
import { formatMinor } from "../lib/money";
import { useAIStatus } from "../lib/queries";
import type {
  AccountType,
  AIAskHistoryMessage,
  AIAskInput,
  AIAskResponse,
  AIProposedAction,
  AIProvider,
  BudgetPeriod,
  PlannedEvent,
  SubscriptionCadence,
  Transaction,
} from "../lib/types";

const linkButtonClass =
  "inline-flex items-center justify-center border-2 border-[#111] bg-[#c7261b] px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-white transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white";

const SUGGESTIONS = [
  "How much did I spend this month?",
  "How are my budgets doing?",
  "Register a $12 expense at the supermarket",
];

/** The conversation lives in memory so navigating away and back keeps it. */
let cachedTurns: ChatTurn[] = [];
let cachedTurnCounter = 0;

/** Clears the in-memory conversation (used by tests). */
export function resetAskConversation(): void {
  cachedTurns = [];
  cachedTurnCounter = 0;
}

function CitedTransactionRow({ transaction }: { transaction: Transaction }) {
  return (
    <tr className="align-top">
      <td className="whitespace-nowrap py-2 pr-4 text-slate-600">
        {formatDate(transaction.date)}
      </td>
      <td className="py-2 pr-4">
        <span className="block max-w-[18rem] truncate font-medium text-slate-900">
          {transaction.counterparty ?? "—"}
        </span>
        {transaction.description ? (
          <span className="block max-w-[18rem] truncate text-xs text-slate-500">
            {transaction.description}
          </span>
        ) : null}
      </td>
      <td
        className={`whitespace-nowrap py-2 pl-4 text-right font-medium tabular-nums ${
          transaction.amount_minor < 0 ? "text-[#c7261b]" : "text-[#0a6b3d]"
        }`}
      >
        {formatMinor(transaction.amount_minor, transaction.currency)}
      </td>
    </tr>
  );
}

function AnswerCard({ answer }: { answer: AIAskResponse }) {
  const usage = formatTokenUsage(answer.usage);

  return (
    <article data-testid="ask-answer" className="flex items-start gap-3">
      <span
        aria-hidden="true"
        className="grid h-8 w-8 shrink-0 place-items-center border-2 border-[#111] bg-[#c7261b] text-[10px] font-black text-white"
      >
        AI
      </span>
      <div className="min-w-0 flex-1 space-y-3 border-2 border-[#111] bg-white p-3">
        <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
          <h2 className="text-[10px] font-bold uppercase tracking-[0.12em] text-[#111]">
            Answer
          </h2>
          <p className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-slate-500">
            <span className="font-medium text-slate-700">
              {providerLabel(answer.provider)} · {answer.model}
            </span>
            {usage ? <span>· {usage}</span> : null}
            {answer.tools_used && answer.tools_used.length > 0 ? (
              <span>· Tools: {answer.tools_used.join(", ")}</span>
            ) : null}
          </p>
        </div>

        <p className="whitespace-pre-wrap text-sm leading-6 text-[#111]">
          {answer.answer}
        </p>

        {answer.insufficient_data ? (
          <p className="border-2 border-[#b36b00] bg-[#fff4df] px-3 py-2 text-sm text-[#7a4a00]">
            <span className="font-bold uppercase tracking-[0.06em]">Insufficient data:</span>{" "}
            the answer could not be fully grounded in the available data.
          </p>
        ) : null}

        <details className="border-t-2 border-[#111] pt-2">
          <summary className="cursor-pointer text-[10px] font-bold uppercase tracking-[0.12em] text-[#111]">
            Sources
          </summary>
          <div className="mt-3 space-y-3">
            <section>
              <h3 className="text-xs font-bold uppercase tracking-[0.08em] text-slate-700">
                Cited transactions
              </h3>
              {answer.cited_transactions.length === 0 ? (
                <p className="mt-1 text-sm text-slate-500">No transactions were cited.</p>
              ) : (
                <div className="mt-2 overflow-x-auto">
                  <table className="min-w-full divide-y divide-slate-200 text-sm">
                    <caption className="sr-only">Cited transactions</caption>
                    <thead>
                      <tr className="text-left text-xs font-medium uppercase tracking-wide text-slate-500">
                        <th scope="col" className="whitespace-nowrap py-2 pr-4">
                          Date
                        </th>
                        <th scope="col" className="py-2 pr-4">
                          Counterparty
                        </th>
                        <th scope="col" className="py-2 pl-4 text-right">
                          Amount
                        </th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-100">
                      {answer.cited_transactions.map((transaction) => (
                        <CitedTransactionRow key={transaction.id} transaction={transaction} />
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </section>

            {answer.citations.aggregate_ids.length > 0 ? (
              <section>
                <h3 className="text-xs font-bold uppercase tracking-[0.08em] text-slate-700">
                  Cited aggregates
                </h3>
                <ul className="mt-1 flex flex-wrap gap-2">
                  {answer.citations.aggregate_ids.map((aggregateId) => (
                    <li
                      key={aggregateId}
                      className="border border-[#111] bg-white px-2 py-1 font-mono text-xs text-slate-700"
                    >
                      {aggregateId}
                    </li>
                  ))}
                </ul>
              </section>
            ) : null}
          </div>
        </details>

        <details className="border-t-2 border-[#111] pt-2">
          <summary className="cursor-pointer text-[10px] font-bold uppercase tracking-[0.12em] text-[#111]">
            Context
          </summary>
          <p className="mt-2 text-sm text-slate-500">{answer.context_summary}</p>
        </details>

        <p className="text-xs text-slate-500">
          AI answers can be wrong. Check the cited rows before acting on them.
        </p>
      </div>
    </article>
  );
}

interface DraftState {
  action: AIProposedAction;
  status: "pending" | "confirming" | "confirmed" | "dismissed";
  error: string | null;
  confirmedLabel: string | null;
}

interface ChatTurn {
  id: string;
  question: string;
  attachments: SelectedAskAttachment[];
  answer: AIAskResponse | null;
  drafts: DraftState[];
  pending: boolean;
  error: ErrorInfo | null;
}

function buildHistory(turns: ChatTurn[]): AIAskHistoryMessage[] {
  const history: AIAskHistoryMessage[] = [];
  for (const turn of turns) {
    if (!turn.answer) {
      continue;
    }
    history.push({
      role: "user",
      content: (turn.question || "Attachment").slice(0, 4000),
    });
    history.push({
      role: "assistant",
      content: turn.answer.answer.slice(0, 4000),
    });
  }
  return history.slice(-8);
}

function DraftCard({
  draft,
  onConfirm,
  onDismiss,
}: {
  draft: DraftState;
  onConfirm: () => void;
  onDismiss: () => void;
}) {
  const { action } = draft;
  const active = draft.status === "pending" || draft.status === "confirming";
  const recurring =
    action.kind === "create_planned_event" || action.kind === "create_subscription";
  const title =
    action.kind === "create_account"
      ? "Account draft"
      : action.kind === "create_category"
        ? "Category draft"
        : recurring
          ? `${action.direction === "income" ? "Recurring income" : "Recurring expense"} draft`
          : action.kind === "create_goal"
            ? "Goal draft"
            : action.kind === "create_budget"
              ? "Budget draft"
              : `${action.direction === "income" ? "Income" : "Expense"} draft`;
  const duplicates = action.duplicate_transactions ?? [];
  const headline =
    action.kind === "create_account" || action.kind === "create_category"
      ? (action.name ?? "—")
      : recurring
        ? action.name ?? action.counterparty ?? "Recurring item"
        : action.kind === "create_goal"
          ? action.name ?? "Savings goal"
          : action.kind === "create_budget"
            ? action.category_name ?? "All expense categories"
            : action.counterparty ?? action.description ?? "Transaction";
  const showsDirection =
    !action.kind.includes("goal") &&
    !action.kind.includes("budget") &&
    action.kind !== "create_account" &&
    action.kind !== "create_category";
  const showsAmount = action.kind !== "create_category";

  return (
    <div className="border-2 border-[#111] bg-white p-3" data-testid="ask-draft">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <p className="text-[10px] font-bold uppercase tracking-[0.12em] text-[#c7261b]">
          {title}
        </p>
        <div className="flex items-center gap-2">
          {showsDirection ? (
            <Badge tone={action.direction === "income" ? "success" : "neutral"}>
              {action.direction === "income" ? "Income" : "Expense"}
            </Badge>
          ) : null}
          {showsAmount ? (
            <span className="font-semibold tabular-nums">
              {formatMinor(action.amount_minor, action.currency)}
            </span>
          ) : null}
        </div>
      </div>
      <p className="mt-1 text-sm font-semibold text-[#111]">{headline}</p>
      <dl className="mt-2 grid gap-x-4 gap-y-1 text-xs text-slate-600 sm:grid-cols-2">
        {action.kind === "create_account" ? (
          <>
            <div className="flex gap-1">
              <dt className="font-medium">Type:</dt>
              <dd>{action.account_type ?? "other"}</dd>
            </div>
            <div className="flex gap-1">
              <dt className="font-medium">Currency:</dt>
              <dd>{action.currency}</dd>
            </div>
            <div className="flex gap-1">
              <dt className="font-medium">Opening balance:</dt>
              <dd>{action.amount_formatted}</dd>
            </div>
          </>
        ) : null}
        {action.kind === "create_category" ? (
          <>
            <div className="flex gap-1">
              <dt className="font-medium">Kind:</dt>
              <dd>{action.direction === "income" ? "Income" : "Expense"}</dd>
            </div>
            <div className="flex gap-1">
              <dt className="font-medium">Bucket:</dt>
              <dd>{action.bucket ?? "None"}</dd>
            </div>
          </>
        ) : null}
        {action.kind !== "create_budget" &&
        action.kind !== "create_subscription" &&
        action.kind !== "create_account" &&
        action.kind !== "create_category" ? (
          <div className="flex gap-1">
            <dt className="font-medium">Account:</dt>
            <dd>
              {action.account_name ?? (action.kind === "create_goal" ? "No linked account" : "No account")}
            </dd>
          </div>
        ) : null}
        {action.date ? (
          <div className="flex gap-1">
            <dt className="font-medium">{action.kind === "create_subscription" ? "Next renewal:" : "Date:"}</dt>
            <dd>{action.date}</dd>
          </div>
        ) : null}
        {action.kind === "create_transaction" ||
        action.kind === "create_planned_event" ||
        action.kind === "create_budget" ? (
          <div className="flex gap-1">
            <dt className="font-medium">Category:</dt>
            <dd>{action.category_name ?? "Uncategorized"}</dd>
          </div>
        ) : null}
        {action.kind === "create_planned_event" ? (
          <div className="flex gap-1">
            <dt className="font-medium">Recurrence:</dt>
            <dd>{action.recurrence ?? "none"}</dd>
          </div>
        ) : null}
        {action.kind === "create_subscription" ? (
          <div className="flex gap-1">
            <dt className="font-medium">Cadence:</dt>
            <dd>{action.recurrence ?? "monthly"}</dd>
          </div>
        ) : null}
        {action.kind === "create_budget" ? (
          <div className="flex gap-1">
            <dt className="font-medium">Period:</dt>
            <dd>{action.period ?? "month"}</dd>
          </div>
        ) : null}
        {action.description ? (
          <div className="flex gap-1 sm:col-span-2">
            <dt className="font-medium">Description:</dt>
            <dd>{action.description}</dd>
          </div>
        ) : null}
      </dl>

      {duplicates.length > 0 ? (
        <div
          role="alert"
          className="mt-3 border-2 border-[#b36b00] bg-[#fff4df] px-3 py-2 text-xs text-[#7a4a00]"
        >
          <p className="font-bold uppercase tracking-[0.06em]">
            Possible duplicate already in your ledger
          </p>
          <ul className="mt-1 list-disc pl-4">
            {duplicates.map((duplicate) => (
              <li key={duplicate.id}>
                {duplicate.counterparty ?? "Unknown"} · {formatDate(duplicate.date)} ·{" "}
                {formatMinor(duplicate.amount_minor, duplicate.currency)}
              </li>
            ))}
          </ul>
        </div>
      ) : null}

      {draft.error ? (
        <div className="mt-3">
          <ErrorBanner message={draft.error} />
        </div>
      ) : null}

      {active ? (
        <div className="mt-3 flex flex-wrap gap-2">
          <Button type="button" onClick={onConfirm} disabled={draft.status === "confirming"}>
            {draft.status === "confirming" ? "Registering…" : "Confirm"}
          </Button>
          <Button
            type="button"
            variant="secondary"
            onClick={onDismiss}
            disabled={draft.status === "confirming"}
          >
            Dismiss
          </Button>
        </div>
      ) : null}

      {draft.status === "confirmed" ? (
        <p
          role="status"
          className="mt-3 border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
        >
          {draft.confirmedLabel ?? "Registered."}
        </p>
      ) : null}
      {draft.status === "dismissed" ? (
        <p className="mt-3 text-xs text-slate-500">Draft dismissed. Nothing was saved.</p>
      ) : null}
    </div>
  );
}

function PlusIcon() {
  return (
    <svg viewBox="0 0 20 20" width="18" height="18" aria-hidden="true" focusable="false">
      <path
        d="M10 3v14M3 10h14"
        stroke="currentColor"
        strokeWidth="2.2"
        strokeLinecap="square"
      />
    </svg>
  );
}

function SendIcon() {
  return (
    <svg viewBox="0 0 20 20" width="18" height="18" aria-hidden="true" focusable="false">
      <path
        d="M10 16V4M4.5 9.5 10 4l5.5 5.5"
        stroke="currentColor"
        strokeWidth="2.2"
        strokeLinecap="square"
        fill="none"
      />
    </svg>
  );
}

function CameraIcon() {
  return (
    <svg viewBox="0 0 20 20" width="18" height="18" aria-hidden="true" focusable="false">
      <path
        d="M3 6h3l1.2-2h5.6L14 6h3v10H3V6Z"
        stroke="currentColor"
        strokeWidth="1.8"
        strokeLinejoin="miter"
        fill="none"
      />
      <circle cx="10" cy="11" r="2.8" stroke="currentColor" strokeWidth="1.8" fill="none" />
    </svg>
  );
}

interface ComposerProps {
  question: string;
  onQuestionChange: (value: string) => void;
  selectedFiles: SelectedAskAttachment[];
  fileError: string | null;
  onFiles: (event: ChangeEvent<HTMLInputElement>) => void;
  onRemoveAttachment: (index: number) => void;
  onCamera: () => void;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  asking: boolean;
  sendDisabled: boolean;
  fileInputRef: RefObject<HTMLInputElement | null>;
  captureInputRef: RefObject<HTMLInputElement | null>;
  textareaRef: RefObject<HTMLTextAreaElement | null>;
  providers: AIProvider[];
  providerId: string;
  onProviderChange: (value: string) => void;
}

function AskComposer({
  question,
  onQuestionChange,
  selectedFiles,
  fileError,
  onFiles,
  onRemoveAttachment,
  onCamera,
  onSubmit,
  asking,
  sendDisabled,
  fileInputRef,
  captureInputRef,
  textareaRef,
  providers,
  providerId,
  onProviderChange,
}: ComposerProps) {
  function handleKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      event.currentTarget.form?.requestSubmit();
    }
  }

  useEffect(() => {
    const node = textareaRef.current;
    if (!node) {
      return;
    }
    node.style.height = "auto";
    node.style.height = `${Math.min(node.scrollHeight, 160)}px`;
  }, [question, textareaRef]);

  return (
    <form
      className="border-2 border-[#111] bg-white focus-within:ring-2 focus-within:ring-[#e23b2e]"
      onSubmit={onSubmit}
      aria-label={t("Ask")}
    >
      {selectedFiles.length > 0 ? (
        <ul className="flex flex-wrap gap-2 border-b-2 border-[#111] p-2">
          {selectedFiles.map((attachment, index) => (
            <li
              key={`${attachment.filename}-${index}`}
              className="flex items-center gap-2 border-2 border-[#111] bg-white p-1.5"
            >
              {attachment.media_type.startsWith("image/") ? (
                <img
                  src={`data:${attachment.media_type};base64,${attachment.data_base64}`}
                  alt={attachment.filename}
                  className="h-10 w-10 border border-[#111] object-cover"
                />
              ) : (
                <Badge tone="neutral">PDF</Badge>
              )}
              <span className="max-w-[10rem] truncate text-xs text-[#111]">
                {attachment.filename}
              </span>
              <button
                type="button"
                aria-label={`Remove ${attachment.filename}`}
                className="grid h-6 w-6 place-items-center border border-[#111] text-xs font-bold text-[#111] hover:bg-[#111] hover:text-white"
                onClick={() => onRemoveAttachment(index)}
              >
                ×
              </button>
            </li>
          ))}
        </ul>
      ) : null}
      {fileError ? (
        <p role="alert" className="border-b-2 border-[#111] px-3 py-2 text-xs font-semibold text-[#c7261b]">
          {fileError}
        </p>
      ) : null}
      <div className="flex items-end gap-2 p-2">
        <label htmlFor="ask-attachments" className="sr-only">
          Attachments
        </label>
        <input
          ref={fileInputRef}
          id="ask-attachments"
          type="file"
          multiple
          accept={ASK_ATTACHMENT_ACCEPT}
          onChange={onFiles}
          className="sr-only"
        />
        <input
          ref={captureInputRef}
          id="ask-camera-capture"
          type="file"
          accept="image/*"
          capture="environment"
          onChange={onFiles}
          aria-hidden="true"
          tabIndex={-1}
          className="sr-only"
        />
        <button
          type="button"
          aria-label={t("Take photo")}
          title={t("Take photo")}
          onClick={onCamera}
          disabled={asking || selectedFiles.length >= MAX_ASK_ATTACHMENTS}
          className="grid h-10 w-10 shrink-0 place-items-center border-2 border-[#111] bg-white text-[#111] transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white disabled:cursor-not-allowed disabled:border-[#bdbdbd] disabled:bg-[#e9e9e9] disabled:text-[#8a8a8a]"
        >
          <CameraIcon />
        </button>
        <button
          type="button"
          aria-label={t("Attach files")}
          title={t("Attach files")}
          onClick={() => fileInputRef.current?.click()}
          className="grid h-10 w-10 shrink-0 place-items-center border-2 border-[#111] bg-white text-[#111] transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white"
        >
          <PlusIcon />
        </button>
        <label htmlFor="ask-question" className="sr-only">
          Message
        </label>
        <textarea
          ref={textareaRef}
          id="ask-question"
          rows={1}
          maxLength={2000}
          placeholder={t("Ask about your money, or attach a receipt…")}
          value={question}
          onChange={(event) => onQuestionChange(event.target.value)}
          onKeyDown={handleKeyDown}
          className="max-h-40 min-h-10 flex-1 resize-none border-0 bg-transparent px-1 py-2 text-base leading-6 text-[#111] placeholder:text-[#6b6b6b] focus:outline-none"
        />
        {providers.length > 1 ? (
          <>
            <label htmlFor="ask-provider" className="sr-only">
              AI provider
            </label>
            <select
              id="ask-provider"
              aria-label={t("AI provider")}
              value={providerId}
              onChange={(event) => onProviderChange(event.target.value)}
              className="hidden h-10 max-w-[11rem] shrink-0 border-2 border-[#111] bg-white px-2 text-xs font-bold uppercase tracking-[0.06em] text-[#111] focus:outline-none focus:ring-2 focus:ring-[#e23b2e] sm:block"
            >
              {providers.map((provider) => (
                <option key={provider.id} value={provider.id}>
                  {providerLabel(provider.provider)} · {provider.model}
                </option>
              ))}
            </select>
          </>
        ) : null}
        <button
          type="submit"
          aria-label={asking ? "Sending…" : "Send"}
          disabled={sendDisabled}
          className="grid h-10 w-10 shrink-0 place-items-center border-2 border-[#111] bg-[#c7261b] text-white transition pointer-coarse:min-h-11 hover:bg-[#111] disabled:cursor-not-allowed disabled:border-[#bdbdbd] disabled:bg-[#e9e9e9] disabled:text-[#8a8a8a]"
        >
          <SendIcon />
        </button>
      </div>
      <div className="flex flex-wrap items-center justify-between gap-2 px-3 pb-2 text-[11px] text-[#5f5f5f]">
        <span>
          {t(
            `Up to ${MAX_ASK_ATTACHMENTS} images (JPEG, PNG, WebP) or PDFs, 5 MiB each.`,
          )}
        </span>
        <span className="tabular-nums">
          {question.length}/2000 · {t("Enter to send · Shift+Enter for a new line")}
        </span>
      </div>
    </form>
  );
}

export function AskPage() {
  const queryClient = useQueryClient();
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const captureInputRef = useRef<HTMLInputElement | null>(null);
  const cameraVideoRef = useRef<HTMLVideoElement | null>(null);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
  const [question, setQuestion] = useState("");
  const [selectedFiles, setSelectedFiles] = useState<SelectedAskAttachment[]>([]);
  const [fileError, setFileError] = useState<string | null>(null);
  const [cameraOpen, setCameraOpen] = useState(false);
  const [cameraFacing, setCameraFacing] = useState<"environment" | "user">("environment");
  const [cameraError, setCameraError] = useState<string | null>(null);
  const [cameraBusy, setCameraBusy] = useState(false);
  const [turns, setTurns] = useState<ChatTurn[]>(() => cachedTurns);
  const [asking, setAsking] = useState(false);
  const [providerId, setProviderId] = useState("");
  const turnCounter = useRef(cachedTurnCounter);
  const statusQuery = useAIStatus();
  const status = statusQuery.data;
  const statusError = statusQuery.error ? describeError(statusQuery.error) : null;
  const canAsk = status?.available === true;
  const providersQuery = useQuery({
    queryKey: ["ai", "providers"],
    queryFn: api.aiProviders,
    enabled: canAsk,
  });
  const providers = (providersQuery.data ?? []).filter((provider) => provider.enabled);
  const activeProviderId =
    providerId !== "" && providers.some((provider) => provider.id === providerId)
      ? providerId
      : (providers[0]?.id ?? "");

  useEffect(() => {
    cachedTurns = turns;
  }, [turns]);

  useEffect(() => {
    if (!cameraOpen) {
      return;
    }
    const video = cameraVideoRef.current;
    let cancelled = false;
    let stream: MediaStream | null = null;
    setCameraError(null);
    setCameraBusy(true);
    navigator.mediaDevices
      .getUserMedia({
        video: { facingMode: { ideal: cameraFacing } },
        audio: false,
      })
      .then((media) => {
        if (cancelled) {
          media.getTracks().forEach((track) => track.stop());
          return;
        }
        stream = media;
        if (video !== null) {
          video.srcObject = media;
          try {
            const started = video.play();
            if (started && typeof started.catch === "function") {
              void started.catch(() => undefined);
            }
          } catch {
            // Autoplay/preview failures do not block capture.
          }
        }
        setCameraBusy(false);
      })
      .catch((error: unknown) => {
        if (!cancelled) {
          setCameraError(cameraErrorMessage(error));
          setCameraBusy(false);
        }
      });
    return () => {
      cancelled = true;
      stream?.getTracks().forEach((track) => track.stop());
      stream = null;
      if (video !== null) {
        video.srcObject = null;
      }
    };
  }, [cameraOpen, cameraFacing]);

  function openCamera() {
    setFileError(null);
    if (!cameraSupported()) {
      captureInputRef.current?.click();
      return;
    }
    setCameraFacing("environment");
    setCameraError(null);
    setCameraOpen(true);
  }

  function closeCamera() {
    setCameraOpen(false);
    setCameraError(null);
    setCameraBusy(false);
  }

  async function takePhoto() {
    const video = cameraVideoRef.current;
    if (video === null || cameraBusy) {
      return;
    }
    setCameraBusy(true);
    try {
      const attachment = await captureCameraFrame(video);
      if (selectedFiles.length >= MAX_ASK_ATTACHMENTS) {
        setCameraError(t(`Up to ${MAX_ASK_ATTACHMENTS} attachments per message.`));
        return;
      }
      setSelectedFiles((previous) => [...previous, attachment]);
      setFileError(null);
      closeCamera();
    } catch (caught) {
      setCameraError(
        caught instanceof Error ? caught.message : t("Could not capture the photo."),
      );
    } finally {
      setCameraBusy(false);
    }
  }

  function patchTurn(turnId: string, update: (turn: ChatTurn) => ChatTurn) {
    setTurns((previous) =>
      previous.map((turn) => (turn.id === turnId ? update(turn) : turn)),
    );
  }

  function patchDraft(
    turnId: string,
    draftIndex: number,
    update: (draft: DraftState) => DraftState,
  ) {
    patchTurn(turnId, (turn) => ({
      ...turn,
      drafts: turn.drafts.map((draft, index) =>
        index === draftIndex ? update(draft) : draft,
      ),
    }));
  }

  async function handleFiles(event: ChangeEvent<HTMLInputElement>) {
    const files = Array.from(event.target.files ?? []);
    event.target.value = "";
    if (files.length === 0) {
      return;
    }
    setFileError(null);
    const next = [...selectedFiles];
    for (const file of files) {
      if (next.length >= MAX_ASK_ATTACHMENTS) {
        setFileError(t(`Up to ${MAX_ASK_ATTACHMENTS} attachments per message.`));
        break;
      }
      const problem = askAttachmentError(file);
      if (problem !== null) {
        setFileError(problem);
        continue;
      }
      try {
        next.push(await readAskAttachment(file));
      } catch (caught) {
        setFileError(caught instanceof Error ? caught.message : "Could not read the file.");
      }
    }
    setSelectedFiles(next);
  }

  function removeAttachment(index: number) {
    setSelectedFiles((previous) => previous.filter((_, itemIndex) => itemIndex !== index));
  }

  function newChat() {
    cachedTurns = [];
    cachedTurnCounter = 0;
    turnCounter.current = 0;
    setTurns([]);
    setQuestion("");
    setSelectedFiles([]);
    setFileError(null);
    if (fileInputRef.current) {
      fileInputRef.current.value = "";
    }
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (asking) {
      return;
    }
    const trimmed = question.trim();
    if (trimmed === "" && selectedFiles.length === 0) {
      return;
    }
    const history = buildHistory(turns);
    const attachments = selectedFiles;
    const input: AIAskInput = { question: trimmed };
    if (activeProviderId !== "") {
      input.provider_id = activeProviderId;
    }
    if (history.length > 0) {
      input.history = history;
    }
    if (attachments.length > 0) {
      input.attachments = attachments.map((attachment) => ({
        filename: attachment.filename,
        media_type: attachment.media_type,
        data_base64: attachment.data_base64,
      }));
    }
    turnCounter.current += 1;
    cachedTurnCounter = turnCounter.current;
    const turnId = `turn-${turnCounter.current}`;
    setTurns((previous) => [
      ...previous,
      {
        id: turnId,
        question: trimmed,
        attachments,
        answer: null,
        drafts: [],
        pending: true,
        error: null,
      },
    ]);
    setQuestion("");
    setSelectedFiles([]);
    setFileError(null);
    if (fileInputRef.current) {
      fileInputRef.current.value = "";
    }
    setAsking(true);
    try {
      const result = await api.askAI(input);
      patchTurn(turnId, (turn) => ({
        ...turn,
        answer: result,
        drafts: (result.proposed_actions ?? []).map((action) => ({
          action,
          status: "pending",
          error: null,
          confirmedLabel: null,
        })),
        pending: false,
      }));
    } catch (caught) {
      patchTurn(turnId, (turn) => ({
        ...turn,
        pending: false,
        error: describeError(caught),
      }));
    } finally {
      setAsking(false);
    }
  }

  async function confirmDraft(turnId: string, draftIndex: number) {
    const turn = turns.find((item) => item.id === turnId);
    const draft = turn?.drafts[draftIndex];
    if (!draft || draft.status === "confirming" || draft.status === "confirmed") {
      return;
    }
    const action = draft.action;
    patchDraft(turnId, draftIndex, (current) => ({
      ...current,
      status: "confirming",
      error: null,
    }));
    try {
      let confirmedLabel: string;
      if (action.kind === "create_subscription") {
        if (!action.date) {
          throw new Error("The draft is missing a next renewal date.");
        }
        const created = await api.createSubscription({
          merchant: action.name ?? action.counterparty ?? "Recurring item",
          amount_minor: Math.abs(action.amount_minor),
          currency: action.currency,
          cadence: (action.recurrence ?? "monthly") as SubscriptionCadence,
          next_renewal: action.date,
          status: "confirmed",
          confidence: 100,
          direction: action.direction,
        });
        confirmedLabel = `Saved recurring ${created.direction === "income" ? "income" : "expense"} "${created.merchant}" (${formatMinor(
          created.amount_minor,
          created.currency,
        )}).`;
      } else if (action.kind === "create_goal") {
        if (!action.date) {
          throw new Error("The draft is missing a target date.");
        }
        const created = await api.createGoal({
          name: action.name ?? "Savings goal",
          target_minor: Math.abs(action.amount_minor),
          currency: action.currency,
          target_date: action.date,
          account_id: action.account_id ?? null,
          priority: 100,
        });
        confirmedLabel = `Created goal "${created.name}" (${formatMinor(
          created.target_minor,
          created.currency,
        )}).`;
      } else if (action.kind === "create_budget") {
        const created = await api.createBudget({
          category_id: action.category_id ?? null,
          period: (action.period ?? "month") as BudgetPeriod,
          amount_minor: Math.abs(action.amount_minor),
          currency: action.currency,
          rollover: false,
        });
        confirmedLabel = `Created budget (${formatMinor(
          created.amount_minor,
          created.currency,
        )}).`;
      } else if (action.kind === "create_account") {
        const created = await api.createAccount({
          name: action.name ?? "Account",
          type: (action.account_type ?? "other") as AccountType,
          currency: action.currency,
          opening_balance_minor: action.amount_minor,
        });
        confirmedLabel = `Created account "${created.name}" (${formatMinor(
          created.opening_balance_minor ?? 0,
          created.currency,
        )}).`;
      } else if (action.kind === "create_category") {
        const created = await api.createCategory({
          name: action.name ?? "Category",
          kind: action.direction === "income" ? "income" : "expense",
          bucket: (action.bucket ?? null) as "needs" | "wants" | "savings" | null,
        });
        confirmedLabel = `Created category "${created.name}".`;
      } else if (action.kind === "create_transaction") {
        if (!action.account_id || !action.date) {
          throw new Error("The draft is missing an account or date.");
        }
        const created = await api.createTransaction({
          account_id: action.account_id,
          date: action.date,
          amount_minor: action.amount_minor,
          currency: action.currency,
          counterparty: action.counterparty ?? null,
          description: action.description ?? null,
          category_id: action.category_id ?? null,
        });
        confirmedLabel = `Registered ${created.counterparty ?? "transaction"} (${formatMinor(
          created.amount_minor,
          created.currency,
        )}).`;
      } else {
        if (!action.date) {
          throw new Error("The draft is missing a date.");
        }
        const created = await api.createPlannedEvent({
          name: action.name ?? action.counterparty ?? "Planned event",
          date: action.date,
          direction: action.direction,
          amount_minor: Math.abs(action.amount_minor),
          currency: action.currency,
          scenario: "base",
          recurrence: (action.recurrence ?? "none") as PlannedEvent["recurrence"],
          include_in_projection: true,
          account_id: action.account_id,
          category_id: action.category_id,
          counterparty: action.counterparty,
          notes: action.notes,
        });
        const signed =
          created.direction === "income" ? created.amount_minor : -created.amount_minor;
        confirmedLabel = `Scheduled "${created.name}" (${formatMinor(
          signed,
          created.currency,
        )}).`;
      }
      patchDraft(turnId, draftIndex, (current) => ({
        ...current,
        status: "confirmed",
        error: null,
        confirmedLabel,
      }));
      void queryClient.invalidateQueries();
    } catch (caught) {
      patchDraft(turnId, draftIndex, (current) => ({
        ...current,
        status: "pending",
        error: describeError(caught).message,
      }));
    }
  }

  function dismissDraft(turnId: string, draftIndex: number) {
    patchDraft(turnId, draftIndex, (current) => ({
      ...current,
      status: "dismissed",
      error: null,
    }));
  }

  function applySuggestion(suggestion: string) {
    setQuestion(suggestion);
    textareaRef.current?.focus();
  }

  const sendDisabled =
    asking || (question.trim() === "" && selectedFiles.length === 0);
  const hasTurns = turns.length > 0;

  const composer = (
    <AskComposer
      question={question}
      onQuestionChange={setQuestion}
      selectedFiles={selectedFiles}
      fileError={fileError}
      onFiles={(event) => void handleFiles(event)}
      onRemoveAttachment={removeAttachment}
      onCamera={openCamera}
      onSubmit={(event) => void handleSubmit(event)}
      asking={asking}
      sendDisabled={sendDisabled}
      fileInputRef={fileInputRef}
      captureInputRef={captureInputRef}
      textareaRef={textareaRef}
      providers={providers}
      providerId={activeProviderId}
      onProviderChange={setProviderId}
    />
  );

  const cameraDialog = cameraOpen ? (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={t("Camera")}
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/80 p-4"
    >
      <div className="w-full max-w-xl border-2 border-[#111] bg-white p-3">
        <div className="flex items-center justify-between gap-2 pb-2">
          <h2 className="text-[11px] font-bold uppercase tracking-[0.12em] text-[#111]">
            {t("Camera")}
          </h2>
          <button
            type="button"
            aria-label={t("Close camera")}
            onClick={closeCamera}
            className="grid h-8 w-8 place-items-center border-2 border-[#111] text-sm font-bold text-[#111] hover:bg-[#111] hover:text-white"
          >
            ×
          </button>
        </div>
        {cameraError !== null ? (
          <p
            role="alert"
            className="mb-2 border-2 border-[#b36b00] bg-[#fff4df] px-3 py-2 text-xs font-semibold text-[#7a4a00]"
          >
            {cameraError}
          </p>
        ) : null}
        <video
          ref={cameraVideoRef}
          playsInline
          muted
          className="aspect-video w-full border-2 border-[#111] bg-[#111] object-cover"
        />
        <div className="mt-3 flex flex-wrap gap-2">
          <Button
            type="button"
            onClick={() => void takePhoto()}
            disabled={cameraBusy || cameraError !== null}
          >
            {t("Take photo")}
          </Button>
          <Button
            type="button"
            variant="secondary"
            onClick={() =>
              setCameraFacing((facing) => (facing === "environment" ? "user" : "environment"))
            }
            disabled={cameraBusy}
          >
            {t("Flip camera")}
          </Button>
          <Button type="button" variant="secondary" onClick={closeCamera}>
            Cancel
          </Button>
        </div>
      </div>
    </div>
  ) : null;

  return (
    <>
      {cameraDialog}
      {statusError ? (
        <div className="mb-4">
          <ErrorBanner message={statusError.message} requestId={statusError.requestId} />
        </div>
      ) : null}

      {statusQuery.isPending ? (
        <Card>
          <Spinner label="Checking AI availability" />
        </Card>
      ) : null}

      {status && !status.available ? (
        <Card title="Ask is disabled" description="No AI provider is configured.">
          <EmptyState
            title="AI is not available"
            description="Add a provider in AI settings to start asking questions. Fin keeps working without AI."
            action={
              <Link className={linkButtonClass} to="/settings/ai">
                Open AI settings
              </Link>
            }
          />
        </Card>
      ) : null}

      {canAsk && !hasTurns ? (
        <div className="flex min-h-[60vh] flex-col items-center justify-center gap-6 pb-6">
          <div className="max-w-2xl text-center">
            <p className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#c7261b]">
              {t("Ask")}
            </p>
            <h1 className="mt-2 text-3xl font-black uppercase leading-none tracking-[-0.03em] text-[#111] sm:text-4xl">
              {t("What do you want to know about your money?")}
            </h1>
            <p className="mx-auto mt-3 max-w-xl text-sm leading-relaxed text-[#5f5f5f]">
              {t(
                "Ask about balances, spending, budgets or goals, or attach a receipt to draft a transaction. Nothing is written without your confirmation.",
              )}
            </p>
          </div>
          <div className="w-full max-w-3xl">{composer}</div>
          <div className="flex flex-wrap items-center justify-center gap-2">
            {SUGGESTIONS.map((suggestion) => (
              <button
                key={suggestion}
                type="button"
                onClick={() => applySuggestion(t(suggestion))}
                className="border-2 border-[#111] bg-white px-3 py-1.5 text-xs text-[#111] transition hover:bg-[#111] hover:text-white"
              >
                {t(suggestion)}
              </button>
            ))}
          </div>
        </div>
      ) : null}

      {canAsk && hasTurns ? (
        <>
          <div className="mb-4 flex flex-wrap items-start justify-between gap-3">
            <div className="min-w-0">
              <h1 className="text-3xl font-black uppercase leading-none tracking-[-0.04em] text-[#111]">
                {t("Ask")}
              </h1>
              <p className="mt-2 max-w-2xl text-sm leading-relaxed text-[#5f5f5f]">
                {t(
                  "Fin builds a bounded context from balances, reports, budgets and recent transactions. Nothing is written without your confirmation.",
                )}
              </p>
            </div>
            <Button type="button" variant="secondary" onClick={newChat}>
              New chat
            </Button>
          </div>

          <div className="space-y-4">
            {turns.map((turn) => (
              <div key={turn.id} className="space-y-3">
                <div className="flex justify-end">
                  <div className="max-w-[85%] border-2 border-[#111] bg-[#111] px-3 py-2 text-sm text-white">
                    <p className="whitespace-pre-wrap">
                      {turn.question || "(attachment)"}
                    </p>
                    {turn.attachments.length > 0 ? (
                      <ul className="mt-2 space-y-1">
                        {turn.attachments.map((attachment, index) => (
                          <li
                            key={`${turn.id}-attachment-${index}`}
                            className="flex items-center gap-2 text-[11px] text-white/75"
                          >
                            {attachment.media_type.startsWith("image/") ? (
                              <img
                                src={`data:${attachment.media_type};base64,${attachment.data_base64}`}
                                alt={attachment.filename}
                                className="h-10 w-10 border border-white/40 object-cover"
                              />
                            ) : (
                              <span className="font-bold uppercase">PDF</span>
                            )}
                            <span className="truncate">{attachment.filename}</span>
                          </li>
                        ))}
                      </ul>
                    ) : null}
                  </div>
                </div>

                {turn.pending ? (
                  <Card>
                    <Spinner label="Waiting for the answer" />
                  </Card>
                ) : null}

                {turn.error ? (
                  <ErrorBanner
                    message={turn.error.message}
                    requestId={turn.error.requestId}
                  />
                ) : null}

                {turn.answer ? (
                  <>
                    <AnswerCard answer={turn.answer} />
                    {turn.drafts.length > 0 ? (
                      <div className="space-y-2">
                        {turn.drafts.map((draft, index) => (
                          <DraftCard
                            key={`${turn.id}-draft-${index}`}
                            draft={draft}
                            onConfirm={() => void confirmDraft(turn.id, index)}
                            onDismiss={() => dismissDraft(turn.id, index)}
                          />
                        ))}
                      </div>
                    ) : null}
                  </>
                ) : null}
              </div>
            ))}
          </div>

          <div className="sticky bottom-0 z-10 mt-4 bg-white pt-2">{composer}</div>
        </>
      ) : null}
    </>
  );
}
