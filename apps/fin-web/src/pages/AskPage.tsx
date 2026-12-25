import { useRef, useState, type ChangeEvent, type FormEvent } from "react";
import { Link } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";

import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  Spinner,
  TextAreaField,
} from "../components/ui";
import { api, describeError, type ErrorInfo } from "../lib/api";
import { formatTokenUsage, providerLabel } from "../lib/ai";
import {
  ASK_ATTACHMENT_ACCEPT,
  MAX_ASK_ATTACHMENTS,
  askAttachmentError,
  readAskAttachment,
  type SelectedAskAttachment,
} from "../lib/askAttachments";
import { formatDate } from "../lib/format";
import { formatMinor } from "../lib/money";
import { useAIStatus } from "../lib/queries";
import type {
  AIAskHistoryMessage,
  AIAskInput,
  AIAskResponse,
  AIProposedAction,
  PlannedEvent,
  Transaction,
} from "../lib/types";

const linkButtonClass =
  "inline-flex items-center justify-center border-2 border-[#111] bg-[#c7261b] px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-white transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white";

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
    <Card title="Answer">
      <div className="space-y-5">
        <p className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-slate-500">
          <span className="font-medium text-slate-700">
            {providerLabel(answer.provider)} · {answer.model}
          </span>
          {usage ? <span>· {usage}</span> : null}
          {answer.tools_used && answer.tools_used.length > 0 ? (
            <span>· Tools: {answer.tools_used.join(", ")}</span>
          ) : null}
        </p>

        <p className="whitespace-pre-wrap text-sm leading-6 text-slate-900">
          {answer.answer}
        </p>

        {answer.insufficient_data ? (
          <p className="rounded-md border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900">
            <span className="font-medium">Insufficient data:</span> the answer could not be
            fully grounded in the available data.
          </p>
        ) : null}

        <section>
          <h3 className="text-sm font-semibold text-slate-900">Cited transactions</h3>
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
            <h3 className="text-sm font-semibold text-slate-900">Cited aggregates</h3>
            <ul className="mt-1 flex flex-wrap gap-2">
              {answer.citations.aggregate_ids.map((aggregateId) => (
                <li
                  key={aggregateId}
                  className="rounded bg-slate-100 px-2 py-1 font-mono text-xs text-slate-700"
                >
                  {aggregateId}
                </li>
              ))}
            </ul>
          </section>
        ) : null}

        <section>
          <h3 className="text-sm font-semibold text-slate-900">Context used</h3>
          <p className="mt-1 text-sm text-slate-500">{answer.context_summary}</p>
        </section>

        <p className="text-xs text-slate-500">
          AI answers can be wrong. Check the cited rows before acting on them.
        </p>
      </div>
    </Card>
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
  const title =
    action.kind === "create_planned_event"
      ? `${action.direction === "income" ? "Recurring income" : "Recurring expense"} draft`
      : `${action.direction === "income" ? "Income" : "Expense"} draft`;
  const duplicates = action.duplicate_transactions ?? [];
  const headline =
    action.kind === "create_planned_event"
      ? action.name ?? action.counterparty ?? "Planned event"
      : action.counterparty ?? action.description ?? "Transaction";

  return (
    <div className="border-2 border-[#111] bg-white p-3" data-testid="ask-draft">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <p className="text-[10px] font-bold uppercase tracking-[0.12em] text-[#c7261b]">
          {title}
        </p>
        <div className="flex items-center gap-2">
          <Badge tone={action.direction === "income" ? "success" : "neutral"}>
            {action.direction === "income" ? "Income" : "Expense"}
          </Badge>
          <span className="font-semibold tabular-nums">
            {formatMinor(action.amount_minor, action.currency)}
          </span>
        </div>
      </div>
      <p className="mt-1 text-sm font-semibold text-[#111]">{headline}</p>
      <dl className="mt-2 grid gap-x-4 gap-y-1 text-xs text-slate-600 sm:grid-cols-2">
        <div className="flex gap-1">
          <dt className="font-medium">Account:</dt>
          <dd>{action.account_name ?? "No account"}</dd>
        </div>
        <div className="flex gap-1">
          <dt className="font-medium">Date:</dt>
          <dd>{action.date ?? "—"}</dd>
        </div>
        <div className="flex gap-1">
          <dt className="font-medium">Category:</dt>
          <dd>{action.category_name ?? "Uncategorized"}</dd>
        </div>
        {action.kind === "create_planned_event" ? (
          <div className="flex gap-1">
            <dt className="font-medium">Recurrence:</dt>
            <dd>{action.recurrence ?? "none"}</dd>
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

export function AskPage() {
  const queryClient = useQueryClient();
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const [question, setQuestion] = useState("");
  const [selectedFiles, setSelectedFiles] = useState<SelectedAskAttachment[]>([]);
  const [fileError, setFileError] = useState<string | null>(null);
  const [turns, setTurns] = useState<ChatTurn[]>([]);
  const [asking, setAsking] = useState(false);
  const turnCounter = useRef(0);
  const statusQuery = useAIStatus();
  const status = statusQuery.data;
  const statusError = statusQuery.error ? describeError(statusQuery.error) : null;
  const canAsk = status?.available === true;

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
        setFileError(`Up to ${MAX_ASK_ATTACHMENTS} attachments per message.`);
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
      if (action.kind === "create_transaction") {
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

  const sendDisabled =
    asking || (question.trim() === "" && selectedFiles.length === 0);

  return (
    <>
      <PageHeader
        title="Ask"
        description="Chat about your money, attach receipts or bank transfers, and confirm drafts to register expenses, income and recurring events."
        actions={
          turns.length > 0 ? (
            <Button type="button" variant="secondary" onClick={newChat}>
              New chat
            </Button>
          ) : null
        }
      />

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
        <Card
          title="Ask is disabled"
          description="No AI provider is available for this account."
        >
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

      {canAsk ? (
        <div className="space-y-4">
          <Card
            title="Message"
            description="The API builds a bounded context from balances, reports, budgets, forecasts, subscriptions and recent transactions. Nothing is written without your confirmation."
          >
            <form className="space-y-3" onSubmit={handleSubmit}>
              <TextAreaField
                label="Message"
                rows={3}
                maxLength={2000}
                placeholder="e.g. Registrá un gasto de $12 en Bodega, o adjuntá una transferencia recibida"
                value={question}
                onChange={(event) => setQuestion(event.target.value)}
                hint={`${question.length}/2000 characters. The model never runs SQL and never writes to the ledger.`}
              />
              <div className="space-y-2">
                <label
                  htmlFor="ask-attachments"
                  className="block text-sm font-medium text-slate-800"
                >
                  Attachments
                </label>
                <input
                  ref={fileInputRef}
                  id="ask-attachments"
                  type="file"
                  multiple
                  accept={ASK_ATTACHMENT_ACCEPT}
                  onChange={(event) => void handleFiles(event)}
                  className="block w-full cursor-pointer rounded-none border-2 border-[#111] bg-white px-3 py-2 text-sm text-[#111] file:mr-3 file:rounded-none file:border-2 file:border-[#111] file:bg-[#f4f4f4] file:px-3 file:py-1.5 file:text-[10px] file:font-bold file:uppercase file:tracking-[0.08em] file:text-[#111]"
                />
                <p className="text-xs text-slate-500">
                  Up to {MAX_ASK_ATTACHMENTS} images (JPEG, PNG, WebP) or PDFs, 5 MiB each. A
                  receipt or sent transfer becomes an expense draft; a received transfer becomes
                  an income draft.
                </p>
                {fileError ? (
                  <p role="alert" className="text-xs font-semibold text-[#c7261b]">
                    {fileError}
                  </p>
                ) : null}
                {selectedFiles.length > 0 ? (
                  <ul className="flex flex-wrap gap-2">
                    {selectedFiles.map((attachment, index) => (
                      <li
                        key={`${attachment.filename}-${index}`}
                        className="flex items-center gap-2 border-2 border-[#111] bg-white p-2"
                      >
                        {attachment.media_type.startsWith("image/") ? (
                          <img
                            src={`data:${attachment.media_type};base64,${attachment.data_base64}`}
                            alt={attachment.filename}
                            className="h-12 w-12 border border-[#111] object-cover"
                          />
                        ) : (
                          <Badge tone="neutral">PDF</Badge>
                        )}
                        <span className="max-w-[12rem] truncate text-xs text-[#111]">
                          {attachment.filename}
                        </span>
                        <button
                          type="button"
                          aria-label={`Remove ${attachment.filename}`}
                          className="text-xs font-bold uppercase tracking-[0.06em] text-[#c7261b] underline underline-offset-2"
                          onClick={() => removeAttachment(index)}
                        >
                          Remove
                        </button>
                      </li>
                    ))}
                  </ul>
                ) : null}
              </div>
              <div className="flex flex-wrap items-center gap-3">
                <Button type="submit" disabled={sendDisabled}>
                  {asking ? "Sending…" : "Send"}
                </Button>
                {asking ? <Spinner label="Waiting for the answer" /> : null}
              </div>
            </form>
          </Card>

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
      ) : null}
    </>
  );
}
