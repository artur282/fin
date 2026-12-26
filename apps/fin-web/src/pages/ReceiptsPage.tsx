import { useEffect, useMemo, useState, type ChangeEvent, type FormEvent } from "react";
import { Link } from "react-router-dom";
import { useMutation, useQueryClient } from "@tanstack/react-query";

import {
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  SelectField,
  Spinner,
  TextField,
} from "../components/ui";
import { providerLabel } from "../lib/ai";
import { api, describeError } from "../lib/api";
import { useAuth } from "../lib/auth";
import {
  formatMinor,
  isValidCurrencyCode,
  minorToDecimalString,
  normalizeCurrency,
} from "../lib/money";
import {
  RECEIPT_IMAGE_MIMES,
  describeOcrError,
  readReceiptImage,
  receiptTotalToTransactionMinor,
  type OcrErrorInfo,
  type SelectedReceiptImage,
} from "../lib/ocr";
import { queryKeys, useAccounts, useExpenseCategories } from "../lib/queries";
import type { AIOCRResponse, Transaction } from "../lib/types";

const linkButtonClass =
  "inline-flex items-center justify-center border-2 border-[#111] bg-[#c7261b] px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-white transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white";

const RECEIPT_FILE_ACCEPT = RECEIPT_IMAGE_MIMES.join(",");

function localError(message: string): OcrErrorInfo {
  return { message, requestId: null, code: null, needsVisionProvider: false };
}

function errorFrom(caught: unknown): OcrErrorInfo {
  return describeOcrError(caught, describeError(caught));
}

function ReceiptsLocalOnly() {
  return (
    <>
      <PageHeader
        title="Receipts"
        description="Read a receipt image with a vision-capable AI provider, check the extracted fields and save it as a transaction."
      />
      <Card
        title="Local profile"
        description="Receipt OCR is not available in a device-only profile yet."
      >
        <EmptyState
          title="Receipt OCR is not available in local mode"
          description="This device-only profile keeps working without receipt OCR. You can still add moves manually."
          action={
            <Link className={linkButtonClass} to="/settings">
              Open settings
            </Link>
          }
        />
      </Card>
    </>
  );
}

export function ReceiptsPage() {
  const { mode } = useAuth();
  if (mode === "local") {
    return <ReceiptsLocalOnly />;
  }
  return <ServerReceiptsPage />;
}

function ServerReceiptsPage() {
  const queryClient = useQueryClient();
  const accountsQuery = useAccounts();
  const categoriesQuery = useExpenseCategories();
  const accounts = accountsQuery.data ?? [];
  const categories = categoriesQuery.data ?? [];

  const activeAccounts = useMemo(
    () => accounts.filter((account) => !account.archived_at),
    [accounts],
  );
  const sortedCategories = useMemo(
    () => [...categories].sort((left, right) => left.name.localeCompare(right.name)),
    [categories],
  );

  const [accountId, setAccountId] = useState("");
  const [selectedImage, setSelectedImage] = useState<SelectedReceiptImage | null>(null);
  const [receipt, setReceipt] = useState<AIOCRResponse | null>(null);
  const [form, setForm] = useState({
    merchant: "",
    date: "",
    amount: "",
    currency: "",
    categoryId: "",
  });
  const [direction, setDirection] = useState<"expense" | "income">("expense");
  const [error, setError] = useState<OcrErrorInfo | null>(null);
  const [created, setCreated] = useState<Transaction | null>(null);

  useEffect(() => {
    const selectionIsActive = activeAccounts.some((account) => account.id === accountId);
    if (!selectionIsActive) {
      const nextAccountId = activeAccounts[0]?.id ?? "";
      if (nextAccountId !== accountId) {
        setAccountId(nextAccountId);
      }
    }
  }, [activeAccounts, accountId]);

  const ocrMutation = useMutation({
    mutationFn: (input: { image_base64: string }) => api.ocrReceipt(input),
    onSuccess: (result) => {
      setReceipt(result);
      setDirection(result.direction ?? "expense");
      setForm({
        merchant: result.merchant,
        date: result.date,
        amount: minorToDecimalString(result.amount_minor, result.currency),
        currency: result.currency,
        categoryId: result.suggested_category_id ?? "",
      });
      setError(null);
      setCreated(null);
      setAccountId((current) => {
        const selected = activeAccounts.find((account) => account.id === current);
        if (selected?.currency === result.currency) {
          return current;
        }
        return (
          activeAccounts.find((account) => account.currency === result.currency)?.id ?? current
        );
      });
    },
    onError: (caught) => {
      setReceipt(null);
      setCreated(null);
      setError(errorFrom(caught));
    },
  });

  const createMutation = useMutation({
    mutationFn: api.createTransaction,
    onSuccess: (transaction) => {
      setCreated(transaction);
      setError(null);
      void queryClient.invalidateQueries({ queryKey: queryKeys.transactions });
      void queryClient.invalidateQueries({ queryKey: queryKeys.budgets });
      void queryClient.invalidateQueries({ queryKey: queryKeys.reports });
      void queryClient.invalidateQueries({ queryKey: queryKeys.forecast });
    },
    onError: (caught) => {
      setCreated(null);
      setError(errorFrom(caught));
    },
  });

  async function handleFileChange(event: ChangeEvent<HTMLInputElement>) {
    const input = event.currentTarget;
    const file = input.files?.[0] ?? null;
    setReceipt(null);
    setCreated(null);
    setError(null);
    if (!file) {
      setSelectedImage(null);
      return;
    }
    try {
      const selected = await readReceiptImage(file);
      setSelectedImage(selected);
    } catch (caught) {
      setSelectedImage(null);
      input.value = "";
      setError(errorFrom(caught));
    }
  }

  function handleExtract() {
    setError(null);
    setCreated(null);
    if (selectedImage === null) {
      setError(localError("Choose a receipt image first."));
      return;
    }
    ocrMutation.mutate({ image_base64: selectedImage.base64 });
  }

  function handleConfirm(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    setCreated(null);

    const account = activeAccounts.find((candidate) => candidate.id === accountId);
    if (!account) {
      setError(localError("Choose an account."));
      return;
    }
    const merchant = form.merchant.trim();
    if (merchant === "") {
      setError(localError("Merchant is required."));
      return;
    }
    if (form.date === "") {
      setError(localError("Choose a date."));
      return;
    }
    const currency = normalizeCurrency(form.currency);
    if (!isValidCurrencyCode(currency)) {
      setError(localError("Currency must be a 3-10 character uppercase code."));
      return;
    }
    if (currency !== account.currency) {
      setError(localError("Transaction currency must match the account currency."));
      return;
    }
    let amountMinor: number;
    try {
      amountMinor = receiptTotalToTransactionMinor(form.amount, currency, direction);
    } catch (caught) {
      setError(errorFrom(caught));
      return;
    }

    createMutation.mutate({
      account_id: account.id,
      date: form.date,
      amount_minor: amountMinor,
      currency,
      counterparty: merchant,
      description: null,
      category_id: form.categoryId === "" ? null : form.categoryId,
    });
  }

  const queryError = accountsQuery.error ?? categoriesQuery.error ?? null;
  const queryErrorInfo = queryError ? describeError(queryError) : null;

  return (
    <>
      <PageHeader
        title="Receipts"
        description="Read a receipt image with a vision-capable AI provider, check the extracted fields and save it as a transaction."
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
        {error ? (
          <div className="space-y-2">
            <ErrorBanner message={error.message} requestId={error.requestId} />
            {error.needsVisionProvider ? (
              <Link className={linkButtonClass} to="/settings/ai">
                Open AI settings
              </Link>
            ) : null}
          </div>
        ) : null}

        <Card
          title="Receipt image"
          description="Choose a JPEG, PNG or WebP image up to 5 MiB. The image stays in this page's memory; the API reads it and stores only the extracted fields."
        >
          <div className="space-y-3">
            <div className="space-y-1.5">
              <label
                htmlFor="receipt-file"
                className="block text-sm font-medium text-slate-800"
              >
                Receipt image
              </label>
              <input
                id="receipt-file"
                type="file"
                accept={RECEIPT_FILE_ACCEPT}
                onChange={(event) => void handleFileChange(event)}
                className="block w-full cursor-pointer rounded-none border-2 border-[#111] bg-white px-3 py-2 text-sm text-[#111] file:mr-3 file:rounded-none file:border-2 file:border-[#111] file:bg-[#f4f4f4] file:px-3 file:py-1.5 file:text-[10px] file:font-bold file:uppercase file:tracking-[0.08em] file:text-[#111]"
              />
              <p className="text-xs text-slate-500">
                {selectedImage
                  ? `${selectedImage.filename} loaded.`
                  : `Maximum 5 MiB. Accepted formats: ${RECEIPT_IMAGE_MIMES.join(", ")}.`}
              </p>
            </div>

            {selectedImage ? (
              <figure className="space-y-1">
                <img
                  src={`data:${selectedImage.mime};base64,${selectedImage.base64}`}
                  alt="Receipt preview"
                  className="max-h-80 max-w-full border-2 border-[#111] object-contain"
                />
                <figcaption className="text-xs text-slate-500">
                  {selectedImage.filename}
                </figcaption>
              </figure>
            ) : null}

            <div className="flex flex-wrap items-center gap-3">
              <Button
                onClick={handleExtract}
                disabled={ocrMutation.isPending || selectedImage === null}
              >
                {ocrMutation.isPending ? "Extracting…" : "Extract receipt"}
              </Button>
              {ocrMutation.isPending ? <Spinner label="Extracting receipt" /> : null}
            </div>
          </div>
        </Card>

        {receipt ? (
          <Card
            title="Receipt fields"
            description="Check the extracted merchant, date, total, currency and type. Expenses are saved as negative amounts and income as positive amounts."
          >
            {(receipt.duplicate_transactions ?? []).length > 0 ? (
              <div
                role="status"
                className="mb-4 border-2 border-amber-500 bg-amber-50 px-3 py-2 text-sm text-amber-950"
              >
                <p className="font-semibold">Possible duplicate transaction</p>
                <ul className="mt-1 list-disc pl-5 text-xs">
                  {(receipt.duplicate_transactions ?? []).map((duplicate) => (
                    <li key={duplicate.id}>
                      {duplicate.counterparty ?? "Unknown"} · {duplicate.date} ·{" "}
                      {formatMinor(duplicate.amount_minor, duplicate.currency)}
                    </li>
                  ))}
                </ul>
              </div>
            ) : null}
            {receipt.suggested_category_id ? (
              <p className="mb-3 text-xs text-slate-500">
                Suggested category: {receipt.suggested_category_name} (
                {receipt.suggested_category_source ?? "none"},{" "}
                {receipt.suggested_category_confidence ?? 0}% confidence).
              </p>
            ) : null}
            {activeAccounts.length === 0 ? (
              <EmptyState
                title="No active account available"
                description="Create an account before saving a receipt transaction."
                action={
                  <Link className={linkButtonClass} to="/accounts">
                    Go to accounts
                  </Link>
                }
              />
            ) : (
              <form className="grid gap-3 sm:grid-cols-2" onSubmit={handleConfirm}>
                <TextField
                  label="Merchant"
                  required
                  maxLength={160}
                  value={form.merchant}
                  onChange={(event) => setForm({ ...form, merchant: event.target.value })}
                />
                <TextField
                  label="Date"
                  type="date"
                  required
                  value={form.date}
                  onChange={(event) => setForm({ ...form, date: event.target.value })}
                />
                <SelectField
                  label="Type"
                  value={direction}
                  onChange={(event) =>
                    setDirection(event.target.value === "income" ? "income" : "expense")
                  }
                  hint={
                    direction === "income"
                      ? "Saved as income (positive amount), for example a received transfer."
                      : "Saved as an expense (negative amount), for example a purchase receipt."
                  }
                >
                  <option value="expense">Expense</option>
                  <option value="income">Income</option>
                </SelectField>
                <TextField
                  label="Total"
                  inputMode="decimal"
                  required
                  value={form.amount}
                  onChange={(event) => setForm({ ...form, amount: event.target.value })}
                  hint="Enter the positive total magnitude; the Type above sets the sign. Rounded at the currency precision."
                />
                <TextField
                  label="Currency"
                  required
                  maxLength={3}
                  autoComplete="off"
                  spellCheck={false}
                  value={form.currency}
                  onChange={(event) =>
                    setForm({ ...form, currency: event.target.value.toUpperCase() })
                  }
                  hint="Must match the selected account currency."
                />
                <SelectField
                  label="Account"
                  required
                  value={accountId}
                  onChange={(event) => setAccountId(event.target.value)}
                  hint="The transaction is created in this account."
                >
                  {activeAccounts.map((account) => (
                    <option key={account.id} value={account.id}>
                      {account.name} ({account.currency})
                    </option>
                  ))}
                </SelectField>
                <SelectField
                  label="Category"
                  value={form.categoryId}
                  onChange={(event) => setForm({ ...form, categoryId: event.target.value })}
                >
                  <option value="">Uncategorized</option>
                  {sortedCategories.map((category) => (
                    <option key={category.id} value={category.id}>
                      {category.name}
                    </option>
                  ))}
                </SelectField>

                <div className="flex flex-wrap items-center gap-3 sm:col-span-2">
                  <Button type="submit" disabled={createMutation.isPending}>
                    {createMutation.isPending ? "Saving…" : "Create transaction"}
                  </Button>
                  <span className="text-xs text-slate-500">
                    Extracted by {providerLabel(receipt.provider)} ({receipt.model}).
                  </span>
                </div>

                <div className="sm:col-span-2">
                  {created ? (
                    <p
                      role="status"
                      className="border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
                    >
                      Transaction saved for {created.counterparty ?? "receipt"} (
                      {formatMinor(created.amount_minor, created.currency)}).{" "}
                      <Link to="/transactions" className="underline underline-offset-2">
                        View transactions
                      </Link>
                    </p>
                  ) : null}
                </div>
              </form>
            )}
          </Card>
        ) : null}
      </div>
    </>
  );
}
