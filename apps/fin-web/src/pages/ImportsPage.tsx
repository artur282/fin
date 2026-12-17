import {
  useEffect,
  useMemo,
  useState,
  type ChangeEvent,
  type FormEvent,
} from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";

import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  SelectField,
  Spinner,
  TextField,
} from "../components/ui";
import { api, describeError, type ErrorInfo } from "../lib/api";
import { MAX_FILE_LABEL } from "../lib/constants";
import { formatDate, formatDateTime } from "../lib/format";
import {
  buildImportMapping,
  DEFAULT_IMPORT_MAPPING_FORM,
  fileKind,
  MAX_IMPORT_BYTES,
  mappingToImportForm,
  readFileAsBase64,
  type ImportMappingForm,
} from "../lib/imports";
import { formatMinor } from "../lib/money";
import { queryKeys, useAccounts, useImports } from "../lib/queries";
import type {
  ImportCommitResponse,
  ImportMappingInferInput,
  ImportPdfPreviewInput,
  ImportPreviewInput,
  ImportPreviewResponse,
  ImportSummary,
} from "../lib/types";

const PREVIEW_ROW_LIMIT = 200;

interface SelectedImportFile {
  filename: string;
  kind: "csv" | "pdf";
  /** CSV text, read with File.text(). */
  content?: string;
  /** PDF bytes as standard base64, read with arrayBuffer(). */
  base64?: string;
}

function statusTone(status: string): "neutral" | "warning" | "success" {
  if (status === "committed") return "success";
  if (status === "previewed") return "warning";
  return "neutral";
}

function statusLabel(status: string): string {
  return status === "" ? status : status.charAt(0).toUpperCase() + status.slice(1);
}

export function ImportsPage() {
  const queryClient = useQueryClient();
  const accountsQuery = useAccounts();
  const importsQuery = useImports();
  const accounts = accountsQuery.data ?? [];
  const history = importsQuery.data ?? [];

  const activeAccounts = useMemo(
    () => accounts.filter((account) => !account.archived_at),
    [accounts],
  );
  const accountNames = useMemo(
    () => new Map(accounts.map((account) => [account.id, account.name])),
    [accounts],
  );

  const [accountId, setAccountId] = useState("");
  const [fileInfo, setFileInfo] = useState<SelectedImportFile | null>(null);
  const [mappingForm, setMappingForm] = useState<ImportMappingForm>({
    ...DEFAULT_IMPORT_MAPPING_FORM,
  });
  const [formError, setFormError] = useState<ErrorInfo | null>(null);
  const [preview, setPreview] = useState<ImportPreviewResponse | null>(null);
  const [commitResult, setCommitResult] = useState<ImportCommitResponse | null>(null);
  const [inferNotice, setInferNotice] = useState<string | null>(null);

  useEffect(() => {
    const selectionIsActive = activeAccounts.some((account) => account.id === accountId);
    if (!selectionIsActive) {
      const nextAccountId = activeAccounts[0]?.id ?? "";
      if (nextAccountId !== accountId) {
        setAccountId(nextAccountId);
      }
    }
  }, [activeAccounts, accountId]);

  const previewMutation = useMutation({
    mutationFn: (input: ImportPreviewInput | ImportPdfPreviewInput) =>
      "content_base64" in input ? api.previewPdfImport(input) : api.previewImport(input),
    onSuccess: (result) => {
      setPreview(result);
      setCommitResult(null);
      setFormError(null);
    },
    onError: (caught) => {
      setPreview(null);
      setFormError(describeError(caught));
    },
  });

  const inferMutation = useMutation({
    mutationFn: (input: ImportMappingInferInput) => api.inferImportMapping(input),
    onSuccess: (result) => {
      setMappingForm(mappingToImportForm(result.mapping));
      setInferNotice(
        `Mapping inferred (${result.source}, ${result.confidence}% confidence).`,
      );
      setFormError(null);
    },
    onError: (caught) => {
      setInferNotice(null);
      setFormError(describeError(caught));
    },
  });

  const commitMutation = useMutation({
    mutationFn: (importId: string) => api.commitImport(importId),
    onSuccess: (result) => {
      setCommitResult(result);
      setFormError(null);
      void queryClient.invalidateQueries({ queryKey: queryKeys.imports });
      void queryClient.invalidateQueries({ queryKey: queryKeys.transactions });
      void queryClient.invalidateQueries({ queryKey: queryKeys.budgets });
      void queryClient.invalidateQueries({ queryKey: queryKeys.reports });
      void queryClient.invalidateQueries({ queryKey: queryKeys.forecast });
    },
    onError: (caught) => {
      setCommitResult(null);
      setFormError(describeError(caught));
    },
  });

  async function handleFileChange(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0] ?? null;
    setPreview(null);
    setCommitResult(null);
    setFormError(null);
    setInferNotice(null);

    if (!file) {
      setFileInfo(null);
      return;
    }

    const kind = fileKind(file.name);
    if (kind === "other") {
      setFileInfo(null);
      event.target.value = "";
      setFormError({ message: "Choose a CSV or PDF file.", requestId: null });
      return;
    }
    if (file.size > MAX_IMPORT_BYTES) {
      setFileInfo(null);
      event.target.value = "";
      setFormError({
        message: `CSV and PDF files must be ${MAX_FILE_LABEL} or smaller.`,
        requestId: null,
      });
      return;
    }

    try {
      if (kind === "csv") {
        const content = await file.text();
        setFileInfo({ filename: file.name, kind, content });
      } else {
        const base64 = await readFileAsBase64(file);
        setFileInfo({ filename: file.name, kind, base64 });
      }
    } catch (caught) {
      setFileInfo(null);
      setFormError(describeError(caught));
    }
  }

  function handleInfer() {
    setFormError(null);
    setInferNotice(null);
    if (!fileInfo) {
      setFormError({ message: "Choose a CSV or PDF file first.", requestId: null });
      return;
    }
    if (fileInfo.kind === "pdf") {
      if (fileInfo.base64 === undefined) {
        setFormError({ message: "Choose a CSV or PDF file first.", requestId: null });
        return;
      }
      inferMutation.mutate({
        filename: fileInfo.filename,
        content_base64: fileInfo.base64,
      });
      return;
    }
    if (fileInfo.content === undefined) {
      setFormError({ message: "Choose a CSV or PDF file first.", requestId: null });
      return;
    }
    inferMutation.mutate({ filename: fileInfo.filename, content: fileInfo.content });
  }

  function handlePreview(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setFormError(null);
    setCommitResult(null);

    if (!accountId) {
      setFormError({ message: "Choose an account.", requestId: null });
      return;
    }
    if (!fileInfo) {
      setFormError({ message: "Choose a CSV or PDF file.", requestId: null });
      return;
    }

    let mapping;
    try {
      mapping = buildImportMapping(mappingForm);
    } catch (caught) {
      setFormError(describeError(caught));
      return;
    }

    if (fileInfo.kind === "pdf") {
      if (fileInfo.base64 === undefined) {
        setFormError({ message: "Choose a CSV or PDF file.", requestId: null });
        return;
      }
      previewMutation.mutate({
        account_id: accountId,
        filename: fileInfo.filename,
        content_base64: fileInfo.base64,
        mapping,
      });
      return;
    }

    if (fileInfo.content === undefined) {
      setFormError({ message: "Choose a CSV or PDF file.", requestId: null });
      return;
    }
    previewMutation.mutate({
      account_id: accountId,
      filename: fileInfo.filename,
      content: fileInfo.content,
      mapping,
    });
  }

  const queryError = accountsQuery.error ?? importsQuery.error ?? null;
  const queryErrorInfo = queryError ? describeError(queryError) : null;
  const previewRows = preview ? preview.rows.slice(0, PREVIEW_ROW_LIMIT) : [];
  const canCommit =
    preview !== null && preview.rows_ok > 0 && commitResult === null && !commitMutation.isPending;

  return (
    <>
      <PageHeader
        title="Imports"
        description="Read a bank CSV or PDF locally, preview every row, then commit the valid ones as transactions."
      />

      {queryErrorInfo ? (
        <div className="mb-4">
          <ErrorBanner
            message={queryErrorInfo.message}
            requestId={queryErrorInfo.requestId}
          />
        </div>
      ) : null}

      <div className="space-y-4">
        <Card
          title="Preview an import"
          description="A CSV is read in the browser with File.text(); a PDF is read as bytes and base64-encoded. The server parses both; scanned PDFs fall back to OCR when a vision-capable provider is configured."
        >
          {activeAccounts.length === 0 ? (
            <EmptyState
              title="No active account available"
              description="Create an account before importing transactions."
            />
          ) : (
            <form className="space-y-4" onSubmit={handlePreview}>
              <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
                <SelectField
                  label="Account"
                  required
                  value={accountId}
                  onChange={(event) => setAccountId(event.target.value)}
                  hint="Rows are imported into this account; its currency must match."
                >
                  {activeAccounts.map((account) => (
                    <option key={account.id} value={account.id}>
                      {account.name} ({account.currency})
                    </option>
                  ))}
                </SelectField>

                <div className="space-y-1.5 sm:col-span-2">
                  <label
                    htmlFor="import-file"
                    className="block text-sm font-medium text-slate-800"
                  >
                    CSV or PDF file
                  </label>
                  <input
                    id="import-file"
                    type="file"
                    accept=".csv,.pdf,text/csv,application/pdf"
                    onChange={(event) => void handleFileChange(event)}
                    className="block w-full cursor-pointer rounded-none border-2 border-[#111] bg-white px-3 py-2 text-sm text-[#111] file:mr-3 file:rounded-none file:border-2 file:border-[#111] file:bg-[#f4f4f4] file:px-3 file:py-1.5 file:text-[10px] file:font-bold file:uppercase file:tracking-[0.08em] file:text-[#111]"
                  />
                  <p className="text-xs text-slate-500">
                    {fileInfo
                      ? `${fileInfo.filename} loaded.`
                      : `Maximum ${MAX_FILE_LABEL}. Up to 5000 data rows are accepted by the API. Scanned PDFs are read with OCR when a vision-capable provider is configured.`}
                  </p>
                </div>
              </div>

              <fieldset className="space-y-3">
                <div className="flex flex-wrap items-center gap-3">
                  <legend className="text-sm font-semibold text-slate-900">Mapping</legend>
                  <Button
                    type="button"
                    onClick={handleInfer}
                    disabled={inferMutation.isPending || !fileInfo}
                  >
                    {inferMutation.isPending ? "Inferring…" : "Infer mapping"}
                  </Button>
                  {inferNotice ? (
                    <span className="text-xs text-slate-600">{inferNotice}</span>
                  ) : null}
                </div>
                <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
                  <TextField
                    label="Delimiter"
                    required
                    maxLength={1}
                    value={mappingForm.delimiter}
                    onChange={(event) =>
                      setMappingForm({ ...mappingForm, delimiter: event.target.value })
                    }
                  />
                  <TextField
                    label="Date column"
                    required
                    placeholder="date"
                    value={mappingForm.dateColumn}
                    onChange={(event) =>
                      setMappingForm({ ...mappingForm, dateColumn: event.target.value })
                    }
                  />
                  <TextField
                    label="Amount column"
                    required
                    placeholder="amount"
                    value={mappingForm.amountColumn}
                    onChange={(event) =>
                      setMappingForm({ ...mappingForm, amountColumn: event.target.value })
                    }
                  />
                  <TextField
                    label="Counterparty column"
                    hint="Optional."
                    value={mappingForm.counterpartyColumn}
                    onChange={(event) =>
                      setMappingForm({
                        ...mappingForm,
                        counterpartyColumn: event.target.value,
                      })
                    }
                  />
                  <TextField
                    label="Description column"
                    hint="Optional."
                    value={mappingForm.descriptionColumn}
                    onChange={(event) =>
                      setMappingForm({
                        ...mappingForm,
                        descriptionColumn: event.target.value,
                      })
                    }
                  />
                  <TextField
                    label="Currency column"
                    hint="Optional; must match the account currency."
                    value={mappingForm.currencyColumn}
                    onChange={(event) =>
                      setMappingForm({ ...mappingForm, currencyColumn: event.target.value })
                    }
                  />
                  <TextField
                    label="External ID column"
                    hint="Optional; falls back to a content hash."
                    value={mappingForm.externalIdColumn}
                    onChange={(event) =>
                      setMappingForm({
                        ...mappingForm,
                        externalIdColumn: event.target.value,
                      })
                    }
                  />
                  <TextField
                    label="Date format"
                    required
                    hint="Python strftime, for example %d/%m/%Y."
                    value={mappingForm.dateFormat}
                    onChange={(event) =>
                      setMappingForm({ ...mappingForm, dateFormat: event.target.value })
                    }
                  />
                </div>
                <label className="flex items-center gap-2 text-sm text-slate-800 pointer-coarse:min-h-11">
                  <input
                    type="checkbox"
                    className="h-6 w-6 shrink-0 rounded border-slate-300 text-teal-700"
                    checked={mappingForm.normalizeCounterparty}
                    onChange={(event) =>
                      setMappingForm({
                        ...mappingForm,
                        normalizeCounterparty: event.target.checked,
                      })
                    }
                  />
                  Normalize counterparties (for example MERPAGO*TIENDA to Tienda)
                </label>
              </fieldset>

              <div className="space-y-2">
                <ErrorBanner
                  message={formError?.message ?? null}
                  requestId={formError?.requestId}
                />
                <Button type="submit" disabled={previewMutation.isPending}>
                  {previewMutation.isPending ? "Previewing…" : "Preview import"}
                </Button>
              </div>
            </form>
          )}
        </Card>

        {preview ? (
          <Card
            title="Preview"
            description={`${preview.rows_ok} valid row${preview.rows_ok === 1 ? "" : "s"}, ${preview.rows_error} with errors, ${preview.duplicates} duplicate${preview.duplicates === 1 ? "" : "s"}. Duplicates are skipped at commit.`}
          >
            <div className="overflow-x-auto">
              <table className="min-w-full divide-y divide-slate-200 text-sm">
                <caption className="sr-only">Parsed import rows</caption>
                <thead>
                  <tr className="text-left text-xs font-medium uppercase tracking-wide text-slate-500">
                    <th scope="col" className="py-2 pr-4">
                      Row
                    </th>
                    <th scope="col" className="py-2 pr-4">
                      Date
                    </th>
                    <th scope="col" className="py-2 pr-4 text-right">
                      Amount
                    </th>
                    <th scope="col" className="hidden py-2 pr-4 md:table-cell">
                      Counterparty
                    </th>
                    <th scope="col" className="hidden py-2 pr-4 lg:table-cell">
                      Description
                    </th>
                    <th scope="col" className="hidden py-2 pr-4 xl:table-cell">
                      External ID
                    </th>
                    <th scope="col" className="py-2">
                      Status
                    </th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100">
                  {previewRows.map((row) => (
                    <tr key={row.row_index} className="align-top">
                      <td className="py-2 pr-4 tabular-nums text-slate-500">
                        {row.row_index}
                      </td>
                      <td className="whitespace-nowrap py-2 pr-4 text-slate-700">
                        {row.date ? formatDate(row.date) : "—"}
                      </td>
                      <td
                        className={`whitespace-nowrap py-2 pr-4 text-right font-medium tabular-nums ${
                          (row.amount_minor ?? 0) < 0 ? "text-[#c7261b]" : "text-[#0a6b3d]"
                        }`}
                      >
                        {row.amount_minor !== null && row.currency
                          ? formatMinor(row.amount_minor, row.currency)
                          : "—"}
                      </td>
                      <td className="hidden max-w-[16rem] truncate py-2 pr-4 text-slate-700 md:table-cell">
                        {row.counterparty ?? "—"}
                      </td>
                      <td className="hidden max-w-[16rem] truncate py-2 pr-4 text-slate-700 lg:table-cell">
                        {row.description ?? "—"}
                      </td>
                      <td className="hidden max-w-[12rem] truncate py-2 pr-4 text-xs text-slate-500 xl:table-cell">
                        {row.external_id ?? "—"}
                      </td>
                      <td className="py-2">
                        {row.error ? (
                          <span className="text-xs font-medium text-red-700">
                            {row.error}
                          </span>
                        ) : row.duplicate ? (
                          <Badge tone="warning">Duplicate</Badge>
                        ) : (
                          <Badge tone="success">OK</Badge>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>

            {preview.rows.length > PREVIEW_ROW_LIMIT ? (
              <p className="mt-2 text-xs text-slate-500">
                Showing the first {PREVIEW_ROW_LIMIT} of {preview.rows.length} parsed rows.
                The commit still processes every row.
              </p>
            ) : null}

            <div className="mt-4 flex flex-wrap items-center gap-3">
              <Button
                onClick={() => commitMutation.mutate(preview.import_id)}
                disabled={!canCommit}
              >
                {commitMutation.isPending ? "Committing…" : "Commit import"}
              </Button>
              {preview.rows_ok === 0 ? (
                <p className="text-sm text-slate-600">
                  There are no valid rows to commit. Fix the file and preview again.
                </p>
              ) : null}
            </div>

            {commitResult ? (
              <p
                role="status"
                className="mt-3 border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
              >
                Created {commitResult.created}, skipped {commitResult.skipped}, errors{" "}
                {commitResult.errors}. Status: {commitResult.status}.
              </p>
            ) : null}
          </Card>
        ) : null}

        <Card
          title="Import history"
          description="Stored imports with their row counts. File contents are not returned by the API."
        >
          {importsQuery.isPending ? (
            <Spinner label="Loading imports" />
          ) : history.length === 0 ? (
            <EmptyState
              title="No imports yet"
              description="Preview an import above; each preview is recorded here with its row counts."
            />
          ) : (
            <div className="overflow-x-auto">
              <table className="min-w-full divide-y divide-slate-200 text-sm">
                <caption className="sr-only">Import history</caption>
                <thead>
                  <tr className="text-left text-xs font-medium uppercase tracking-wide text-slate-500">
                    <th scope="col" className="py-2 pr-4">
                      File
                    </th>
                    <th scope="col" className="py-2 pr-4">
                      Format
                    </th>
                    <th scope="col" className="hidden py-2 pr-4 sm:table-cell">
                      Account
                    </th>
                    <th scope="col" className="py-2 pr-4">
                      Status
                    </th>
                    <th scope="col" className="py-2 pr-4 text-right">
                      Rows ok / errors
                    </th>
                    <th scope="col" className="hidden py-2 pr-4 md:table-cell">
                      Created
                    </th>
                    <th scope="col" className="hidden py-2 md:table-cell">
                      Committed
                    </th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100">
                  {history.map((record: ImportSummary) => (
                    <tr key={record.id}>
                      <td className="max-w-[16rem] truncate py-2 pr-4 font-medium text-slate-900">
                        {record.filename}
                      </td>
                      <td className="py-2 pr-4">
                        <Badge tone="neutral">{record.source_format.toUpperCase()}</Badge>
                      </td>
                      <td className="hidden py-2 pr-4 text-slate-600 sm:table-cell">
                        {accountNames.get(record.account_id) ?? "Unknown account"}
                      </td>
                      <td className="py-2 pr-4">
                        <Badge tone={statusTone(record.status)}>
                          {statusLabel(record.status)}
                        </Badge>
                      </td>
                      <td className="py-2 pr-4 text-right tabular-nums text-slate-700">
                        {record.rows_ok} / {record.rows_error}
                      </td>
                      <td className="hidden whitespace-nowrap py-2 pr-4 text-slate-600 md:table-cell">
                        {formatDateTime(record.created_at)}
                      </td>
                      <td className="hidden whitespace-nowrap py-2 text-slate-600 md:table-cell">
                        {record.committed_at ? formatDateTime(record.committed_at) : "—"}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </Card>
      </div>
    </>
  );
}
