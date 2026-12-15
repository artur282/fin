import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { Account, ImportPreviewResponse, ImportSummary } from "../lib/types";

const mocks = vi.hoisted(() => ({
  accounts: vi.fn(),
  imports: vi.fn(),
  previewImport: vi.fn(),
  previewPdfImport: vi.fn(),
  commitImport: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    accounts: mocks.accounts,
    imports: mocks.imports,
    previewImport: mocks.previewImport,
    previewPdfImport: mocks.previewPdfImport,
    commitImport: mocks.commitImport,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

import { MAX_FILE_BYTES, MAX_FILE_LABEL } from "../lib/constants";
import { ImportsPage } from "./ImportsPage";

const account: Account = {
  id: "0190f000-0000-7000-8000-000000000010",
  name: "Everyday",
  type: "checking",
  currency: "EUR",
  institution: null,
  opening_balance_minor: 0,
  archived_at: null,
  version: 1,
  created_at: "2026-01-01T00:00:00Z",
  updated_at: "2026-01-01T00:00:00Z",
};

const pdfPreview: ImportPreviewResponse = {
  import_id: "0190f000-0000-7000-8000-000000000020",
  rows: [
    {
      row_index: 1,
      date: "2026-01-02",
      amount_minor: -1234,
      currency: "EUR",
      counterparty: "Shop",
      description: null,
      external_id: null,
      duplicate: false,
      error: null,
    },
  ],
  rows_ok: 1,
  rows_error: 0,
  duplicates: 0,
};

const pdfHistory: ImportSummary = {
  id: "0190f000-0000-7000-8000-000000000020",
  account_id: account.id,
  filename: "statement.pdf",
  status: "previewed",
  rows_ok: 1,
  rows_error: 0,
  created_at: "2026-01-02T10:00:00Z",
  committed_at: null,
  file_hash: "a".repeat(64),
  source_format: "pdf",
};

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <ImportsPage />
    </QueryClientProvider>,
  );
}

async function chooseFile(file: File) {
  const input = screen.getByLabelText("CSV or PDF file");
  fireEvent.change(input, { target: { files: [file] } });
}

function submitPreview() {
  const form = screen.getByRole("button", { name: "Preview import" }).closest("form");
  if (!form) {
    throw new Error("Preview form not found");
  }
  fireEvent.submit(form);
}

describe("ImportsPage", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.accounts.mockResolvedValue([account]);
    mocks.imports.mockResolvedValue([]);
    mocks.previewImport.mockResolvedValue(pdfPreview);
    mocks.previewPdfImport.mockResolvedValue(pdfPreview);
  });

  afterEach(() => {
    cleanup();
  });

  it("sends a PDF file to the PDF preview endpoint as base64 and shows its format in history", async () => {
    mocks.imports.mockResolvedValue([pdfHistory]);
    renderPage();

    expect(await screen.findByRole("option", { name: /Everyday/ })).toBeTruthy();
    expect(await screen.findByText("PDF")).toBeTruthy();

    const file = new File(["%PDF-1.4 test"], "statement.pdf", {
      type: "application/pdf",
    });
    await chooseFile(file);
    expect(await screen.findByText("statement.pdf loaded.")).toBeTruthy();

    submitPreview();

    await waitFor(() => expect(mocks.previewPdfImport).toHaveBeenCalledTimes(1));
    expect(mocks.previewImport).not.toHaveBeenCalled();
    expect(mocks.previewPdfImport.mock.calls[0]?.[0]).toMatchObject({
      account_id: account.id,
      filename: "statement.pdf",
      content_base64: btoa("%PDF-1.4 test"),
      mapping: expect.objectContaining({ date_column: "date", amount_column: "amount" }),
    });

    expect(await screen.findByText(/1 valid row/)).toBeTruthy();
  });

  it("keeps the CSV text path for CSV files", async () => {
    renderPage();
    expect(await screen.findByRole("option", { name: /Everyday/ })).toBeTruthy();

    const csv = "date,amount\n2026-01-02,-12.34\n";
    const file = new File([csv], "statement.csv", { type: "text/csv" });
    await chooseFile(file);
    expect(await screen.findByText("statement.csv loaded.")).toBeTruthy();

    submitPreview();

    await waitFor(() => expect(mocks.previewImport).toHaveBeenCalledTimes(1));
    expect(mocks.previewPdfImport).not.toHaveBeenCalled();
    expect(mocks.previewImport.mock.calls[0]?.[0]).toMatchObject({
      account_id: account.id,
      filename: "statement.csv",
      content: csv,
    });
  });

  it("rejects unknown extensions with a clear message", async () => {
    renderPage();
    expect(await screen.findByRole("option", { name: /Everyday/ })).toBeTruthy();

    const file = new File(["notes"], "notes.txt", { type: "text/plain" });
    await chooseFile(file);

    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain("CSV or PDF");
    expect(screen.queryByText("notes.txt loaded.")).toBeNull();
    expect(mocks.previewImport).not.toHaveBeenCalled();
    expect(mocks.previewPdfImport).not.toHaveBeenCalled();
  });

  it("rejects files over the centralized size limit with a clear message", async () => {
    renderPage();
    expect(await screen.findByRole("option", { name: /Everyday/ })).toBeTruthy();

    const file = new File([new Uint8Array(MAX_FILE_BYTES + 1)], "big.csv", {
      type: "text/csv",
    });
    await chooseFile(file);

    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain(MAX_FILE_LABEL);
    expect(screen.queryByText("big.csv loaded.")).toBeNull();
  });

  it("mentions scanned-PDF OCR support instead of the old unsupported copy", async () => {
    renderPage();
    expect(await screen.findByRole("option", { name: /Everyday/ })).toBeTruthy();

    expect(
      screen.getByText(
        /Scanned PDFs are read with OCR when a vision-capable provider is configured\./,
      ),
    ).toBeTruthy();
    expect(screen.getByText(new RegExp(`Maximum ${MAX_FILE_LABEL}\\.`))).toBeTruthy();
    expect(screen.queryByText(/scanned PDFs are not supported/i)).toBeNull();
    expect(screen.queryByText(/OCR is not supported/i)).toBeNull();
  });

  it("shows the typed unavailable-provider error for a scanned PDF", async () => {
    mocks.previewPdfImport.mockRejectedValue(
      new Error("no vision-capable AI provider is configured"),
    );
    renderPage();
    expect(await screen.findByRole("option", { name: /Everyday/ })).toBeTruthy();
    await chooseFile(
      new File(["%PDF-1.4 scanned"], "scanned.pdf", { type: "application/pdf" }),
    );
    expect(await screen.findByText("scanned.pdf loaded.")).toBeTruthy();

    submitPreview();

    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain("no vision-capable AI provider is configured");
  });
});
