import { useState, type FormEvent } from "react";
import { Link } from "react-router-dom";
import { useMutation } from "@tanstack/react-query";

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
import { formatDate } from "../lib/format";
import { formatMinor } from "../lib/money";
import { useAIStatus } from "../lib/queries";
import type { AIAskResponse, Transaction } from "../lib/types";

const linkButtonClass =
  "inline-flex items-center justify-center border-2 border-[#111] bg-[#e23b2e] px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-white transition hover:bg-[#111] hover:text-white";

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
    <Card title="Answer" actions={<Badge tone="success">AI</Badge>}>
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

        <section>
          <h3 className="text-sm font-semibold text-slate-900">Cited aggregates</h3>
          {answer.citations.aggregate_ids.length === 0 ? (
            <p className="mt-1 text-sm text-slate-500">No aggregates were cited.</p>
          ) : (
            <ul className="mt-2 flex flex-wrap gap-2">
              {answer.citations.aggregate_ids.map((aggregateId) => (
                <li key={aggregateId}>
                  <code className="bg-[#f4f4f4] px-2 py-0.5 font-mono text-[10px] text-[#111]">
                    {aggregateId}
                  </code>
                </li>
              ))}
            </ul>
          )}
        </section>

        <section>
          <h3 className="text-sm font-semibold text-slate-900">Context used</h3>
          <p className="mt-1 whitespace-pre-wrap text-xs leading-5 text-slate-500">
            {answer.context_summary}
          </p>
        </section>

        <p className="text-xs text-slate-500">
          AI answers can be wrong. Check the cited rows before acting on them.
        </p>
      </div>
    </Card>
  );
}

export function AskPage() {
  const statusQuery = useAIStatus();
  const [question, setQuestion] = useState("");
  const [answer, setAnswer] = useState<AIAskResponse | null>(null);
  const [askError, setAskError] = useState<ErrorInfo | null>(null);

  const askMutation = useMutation({
    mutationFn: api.askAI,
    onSuccess: (result) => {
      setAnswer(result);
      setAskError(null);
    },
    onError: (error) => {
      setAnswer(null);
      setAskError(describeError(error));
    },
  });

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const trimmed = question.trim();
    if (trimmed === "") {
      return;
    }
    setAnswer(null);
    setAskError(null);
    askMutation.mutate({ question: trimmed });
  }

  const status = statusQuery.data;
  const statusError = statusQuery.error ? describeError(statusQuery.error) : null;
  const canAsk = status?.available === true;

  return (
    <>
      <PageHeader
        title="Ask"
        description="Ask questions about your money. Answers are generated by an AI model and cite the data they use."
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
            title="Question"
            description="The API builds a bounded context from balances, reports, budgets, forecasts, subscriptions and recent transactions."
          >
            <form className="space-y-3" onSubmit={handleSubmit}>
              <TextAreaField
                label="Question"
                rows={4}
                maxLength={2000}
                placeholder="e.g. How much did I spend on groceries last month?"
                value={question}
                onChange={(event) => setQuestion(event.target.value)}
                hint={`${question.length}/2000 characters. The model never runs SQL; the API assembles the context.`}
              />
              <div className="flex flex-wrap items-center gap-3">
                <Button
                  type="submit"
                  disabled={askMutation.isPending || question.trim() === ""}
                >
                  {askMutation.isPending ? "Asking…" : "Ask"}
                </Button>
                {askMutation.isPending ? (
                  <Spinner label="Waiting for the answer" />
                ) : null}
              </div>
            </form>
          </Card>

          <ErrorBanner
            message={askError?.message ?? null}
            requestId={askError?.requestId}
          />

          {answer ? <AnswerCard answer={answer} /> : null}
        </div>
      ) : null}
    </>
  );
}
