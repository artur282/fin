import { useEffect, useState, type ChangeEvent } from "react";

import {
  Button,
  Card,
  ErrorBanner,
  PageHeader,
  Spinner,
  TextAreaField,
} from "../components/ui";
import { api, describeError } from "../lib/api";
import { formatMinor } from "../lib/money";
import type { FrameworkApplyResult, FrameworkDocument } from "../lib/types";

export function FrameworkPage() {
  const [filename, setFilename] = useState("marco_gestion_financiera.md");
  const [content, setContent] = useState("");
  const [document, setDocument] = useState<FrameworkDocument | null>(null);
  const [result, setResult] = useState<FrameworkApplyResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api
      .latestFramework()
      .then((doc) => {
        setDocument(doc);
        setFilename(doc.filename);
      })
      .catch(() => undefined);
  }, []);

  async function handleFile(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    if (!file) return;
    setFilename(file.name);
    setContent(await file.text());
    setError(null);
    setNotice(null);
  }

  async function parse() {
    if (!content.trim()) {
      setError("Paste the framework markdown or choose a .md/.txt file first.");
      return;
    }
    setBusy(true);
    setError(null);
    setNotice(null);
    setResult(null);
    try {
      const doc = await api.parseFramework({ filename: filename.trim() || "framework.md", content });
      setDocument(doc);
      setNotice("Framework parsed. Review the draft and apply it to create the ledger entities.");
    } catch (caught) {
      setError(describeError(caught).message);
    } finally {
      setBusy(false);
    }
  }

  async function apply() {
    if (!document) return;
    setBusy(true);
    setError(null);
    setNotice(null);
    try {
      const applied = await api.applyFramework(document.id, {});
      setResult(applied);
      setDocument({ ...document, status: "applied" });
      setNotice("Framework applied to the ledger.");
    } catch (caught) {
      setError(describeError(caught).message);
    } finally {
      setBusy(false);
    }
  }

  const draft = document?.draft;

  return (
    <>
      <PageHeader
        title="Framework"
        description="Send a .md or .txt financial framework to the AI so it extracts accounts, goal, events, reminders and investments, then apply the draft."
      />
      {error ? <div className="mb-4"><ErrorBanner message={error} /></div> : null}
      {notice ? <p role="status" className="mb-4 border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]">{notice}</p> : null}

      <div className="space-y-4">
        <Card title="Upload or paste" description="Markdown or plain text, up to 10 MiB.">
          <div className="space-y-3">
            <div>
              <label className="block text-[10px] font-bold uppercase tracking-[0.14em] text-[#111]" htmlFor="framework-file">File</label>
              <input id="framework-file" type="file" accept=".md,.txt,.markdown,text/markdown,text/plain" onChange={(event) => void handleFile(event)} className="mt-1 block text-sm" />
            </div>
            <TextAreaField
              label="Filename"
              value={filename}
              onChange={(event) => setFilename(event.target.value)}
            />
            <TextAreaField
              label="Framework content"
              value={content}
              onChange={(event) => setContent(event.target.value)}
              rows={10}
            />
            <Button onClick={() => void parse()} disabled={busy}>{busy ? "Working…" : "Parse framework"}</Button>
          </div>
        </Card>

        {document ? (
          <Card title={`Draft · ${document.filename} · ${document.status}`} description={`Parsed with ${document.provider ?? "deterministic rules"}${document.model ? ` / ${document.model}` : ""}.`}>
            {draft ? (
              <div className="space-y-3 text-sm">
                {document.warnings.length > 0 ? (
                  <div className="border-2 border-[#b36b00] bg-[#fff7e6] p-3">
                    <p className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#b36b00]">Warnings</p>
                    <ul className="mt-1 list-disc pl-5">{document.warnings.map((warning) => <li key={warning}>{warning}</li>)}</ul>
                  </div>
                ) : null}
                <p><strong>Accounts:</strong> {draft.accounts.map((account) => `${account.name} (${formatMinor(account.balance_minor, account.currency)})`).join(", ") || "none"}</p>
                <p><strong>Income:</strong> {draft.income.map((entry) => `${entry.name} ${formatMinor(entry.amount_minor, entry.currency)}`).join(", ") || "none"}</p>
                <p><strong>Expenses:</strong> {draft.expenses.map((entry) => `${entry.name} ${formatMinor(entry.amount_minor, entry.currency)}`).join(", ") || "none"}</p>
                <p><strong>Goal:</strong> {draft.goal ? `${draft.goal.name} · ${formatMinor(draft.goal.target_minor, draft.goal.currency)}${draft.goal.target_date ? ` · ${draft.goal.target_date}` : ""}` : "none"}</p>
                <p><strong>Milestones:</strong> {draft.milestones.map((m) => `${m.name} ${formatMinor(m.target_minor, draft.goal?.currency ?? "EUR")}`).join(", ") || "none"}</p>
                <p><strong>Planned events:</strong> {draft.planned_events.map((e) => `${e.date} ${e.name} ${e.direction} ${formatMinor(e.amount_minor, e.currency)}`).join("; ") || "none"}</p>
                <p><strong>Investments:</strong> {draft.investments.map((i) => `${i.name} (${i.asset_class}) ${formatMinor(i.current_value_minor, i.currency)}`).join(", ") || "none"}</p>
                <p><strong>Reminders:</strong> {draft.reminders.map((r) => `${r.due_date} ${r.title}`).join("; ") || "none"}</p>
                <p><strong>Conversion:</strong> {draft.conversion ? `1 ${draft.conversion.from_currency} = ${(draft.conversion.rate_micros / 1_000_000).toFixed(6)} ${draft.conversion.to_currency}` : "none"}</p>
                <p><strong>Pocket scenarios:</strong> {draft.pocket_scenarios.map((p) => `${formatMinor(p.goal_minor, p.currency)} → ${formatMinor(p.pocket_minor, p.currency)}`).join(", ") || "none"}</p>
                <p><strong>Rules:</strong> {draft.rules.length} · <strong>Checklist:</strong> {draft.checklist.length}</p>
                <Button onClick={() => void apply()} disabled={busy || document.status === "applied"}>{document.status === "applied" ? "Already applied" : "Apply to ledger"}</Button>
              </div>
            ) : <Spinner label="Loading draft" />}
          </Card>
        ) : null}

        {result ? (
          <Card title="Applied">
            <p className="text-sm">Accounts {result.created_accounts} · categories {result.created_categories} · goal {result.created_goal_id ? "created" : "skipped"} · milestones {result.created_milestones} · events {result.created_planned_events} · investments {result.created_investments} · reminders {result.created_reminders} · FX {result.created_fx_rate_id ? "created" : "skipped"}</p>
          </Card>
        ) : null}
      </div>
    </>
  );
}
