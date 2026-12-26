import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { MAX_RECEIPT_BYTES } from "../lib/ocr";
import type { Account, AIOCRResponse, Category, Transaction } from "../lib/types";

const mocks = vi.hoisted(() => ({
  accounts: vi.fn(),
  expenseCategories: vi.fn(),
  ocrReceipt: vi.fn(),
  createTransaction: vi.fn(),
  mode: "server" as string,
}));

vi.mock("../lib/api", () => ({
  api: {
    accounts: mocks.accounts,
    expenseCategories: mocks.expenseCategories,
    ocrReceipt: mocks.ocrReceipt,
    createTransaction: mocks.createTransaction,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    status: "authenticated",
    mode: mocks.mode,
    user: {
      id: "user-1",
      email: "demo@example.com",
      base_currency: "EUR",
      created_at: "2026-01-01T00:00:00Z",
    },
    profile: null,
  }),
}));

import { ReceiptsPage } from "./ReceiptsPage";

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

const groceries: Category = {
  id: "cat-food",
  parent_id: null,
  name: "Groceries",
  kind: "expense",
  color: null,
  version: 1,
  created_at: "2026-01-01T00:00:00Z",
  updated_at: "2026-01-01T00:00:00Z",
};

const ocrResponse: AIOCRResponse = {
  merchant: "Mock Merchant",
  date: "2026-01-15",
  amount_minor: 1250,
  currency: "EUR",
  provider: "mock",
  model: "mock-1",
  usage: {
    input_tokens: 10,
    output_tokens: 15,
    total_tokens: 25,
    estimated_cost_micros: 0,
  },
};

const transaction: Transaction = {
  id: "0190f000-0000-7000-8000-000000000030",
  account_id: account.id,
  date: "2026-01-15",
  amount_minor: -1250,
  currency: "EUR",
  counterparty: "Mock Merchant",
  description: null,
  category_id: null,
  notes: null,
  source: "manual",
  external_id: null,
  version: 1,
  created_at: "2026-01-15T10:00:00Z",
  updated_at: "2026-01-15T10:00:00Z",
};

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <ReceiptsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

function imageFile(
  contents = "receipt-bytes",
  name = "receipt.png",
  type = "image/png",
): File {
  return new File([contents], name, { type });
}

async function chooseImage(file: File) {
  fireEvent.change(screen.getByLabelText("Receipt image"), {
    target: { files: [file] },
  });
  return screen.findByAltText("Receipt preview");
}

async function extractReceipt() {
  fireEvent.click(screen.getByRole("button", { name: "Extract receipt" }));
  return screen.findByDisplayValue("Mock Merchant");
}

describe("ReceiptsPage", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    localStorage.clear();
    sessionStorage.clear();
    mocks.mode = "server";
    mocks.accounts.mockResolvedValue([account]);
    mocks.expenseCategories.mockResolvedValue([groceries]);
    mocks.ocrReceipt.mockResolvedValue(ocrResponse);
    mocks.createTransaction.mockResolvedValue(transaction);
  });

  afterEach(() => {
    cleanup();
  });

  it("previews the image, shows a loading state and fills the extracted fields", async () => {
    let resolveOcr: (value: AIOCRResponse) => void = () => undefined;
    mocks.ocrReceipt.mockReturnValue(
      new Promise<AIOCRResponse>((resolve) => {
        resolveOcr = resolve;
      }),
    );
    renderPage();

    const preview = await chooseImage(imageFile());
    expect(preview.getAttribute("src")).toBe(
      "data:image/png;base64," + btoa("receipt-bytes"),
    );
    expect(screen.getByText("receipt.png")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "Extract receipt" }));
    expect(await screen.findByText("Extracting…")).toBeTruthy();
    expect(screen.getByText("Extracting receipt")).toBeTruthy();
    expect(mocks.ocrReceipt).toHaveBeenCalledWith({
      image_base64: btoa("receipt-bytes"),
    });

    await act(async () => {
      resolveOcr(ocrResponse);
    });

    expect(await screen.findByDisplayValue("Mock Merchant")).toBeTruthy();
    expect(screen.getByDisplayValue("2026-01-15")).toBeTruthy();
    expect(screen.getByDisplayValue("12.50")).toBeTruthy();
    expect(screen.getByDisplayValue("EUR")).toBeTruthy();
    expect(screen.getByText(/Extracted by/)).toBeTruthy();
    expect(await screen.findByRole("option", { name: /Everyday/ })).toBeTruthy();
    expect((screen.getByLabelText("Account") as HTMLSelectElement).value).toBe(account.id);
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });

  it("confirms edited fields and creates a negative expense transaction", async () => {
    mocks.createTransaction.mockResolvedValue({
      ...transaction,
      date: "2026-02-01",
      amount_minor: -999,
      counterparty: "Cafe Central",
      category_id: "cat-food",
    });
    renderPage();
    await chooseImage(imageFile());
    await extractReceipt();
    expect(await screen.findByRole("option", { name: /Everyday/ })).toBeTruthy();

    fireEvent.change(screen.getByLabelText("Merchant"), {
      target: { value: "Cafe Central" },
    });
    fireEvent.change(screen.getByLabelText("Date"), {
      target: { value: "2026-02-01" },
    });
    fireEvent.change(screen.getByLabelText("Total"), {
      target: { value: "9.99" },
    });
    fireEvent.change(screen.getByLabelText("Category"), {
      target: { value: "cat-food" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Create transaction" }));

    await waitFor(() => expect(mocks.createTransaction).toHaveBeenCalledTimes(1));
    expect(mocks.createTransaction.mock.calls[0]?.[0]).toEqual({
      account_id: account.id,
      date: "2026-02-01",
      amount_minor: -999,
      currency: "EUR",
      counterparty: "Cafe Central",
      description: null,
      category_id: "cat-food",
    });
    expect(await screen.findByText(/Transaction saved for Cafe Central/)).toBeTruthy();
    const link = screen.getByRole("link", { name: "View transactions" });
    expect(link.getAttribute("href")).toBe("/transactions");
  });

  it("shows the typed no-vision-provider error with an AI settings link", async () => {
    mocks.ocrReceipt.mockRejectedValue(
      Object.assign(new Error("no vision-capable AI provider is configured"), {
        code: "ai_unavailable",
        details: { reason: "no_vision_provider" },
      }),
    );
    renderPage();
    await chooseImage(imageFile());

    fireEvent.click(screen.getByRole("button", { name: "Extract receipt" }));

    expect(
      await screen.findByText("no vision-capable AI provider is configured"),
    ).toBeTruthy();
    const link = screen.getByRole("link", { name: "Open AI settings" });
    expect(link.getAttribute("href")).toBe("/settings/ai");
    expect(screen.queryByLabelText("Merchant")).toBeNull();
  });

  it("shows the cost-cap error from the OCR endpoint", async () => {
    mocks.ocrReceipt.mockRejectedValue(
      Object.assign(new Error("the daily AI cost cap is reached"), {
        code: "cost_cap_exceeded",
        details: { scope: "daily" },
      }),
    );
    renderPage();
    await chooseImage(imageFile());

    fireEvent.click(screen.getByRole("button", { name: "Extract receipt" }));

    expect(await screen.findByText("the daily AI cost cap is reached")).toBeTruthy();
    expect(screen.queryByRole("link", { name: "Open AI settings" })).toBeNull();
  });

  it("rejects unsupported file types before calling OCR", async () => {
    renderPage();

    fireEvent.change(screen.getByLabelText("Receipt image"), {
      target: { files: [imageFile("GIF89a", "receipt.gif", "image/gif")] },
    });

    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain("JPEG, PNG or WebP");
    expect(screen.queryByAltText("Receipt preview")).toBeNull();
    expect(mocks.ocrReceipt).not.toHaveBeenCalled();
  });

  it("rejects images over 5 MiB before calling OCR", async () => {
    renderPage();

    const big = new File([new Uint8Array(MAX_RECEIPT_BYTES + 1)], "big.png", {
      type: "image/png",
    });
    fireEvent.change(screen.getByLabelText("Receipt image"), {
      target: { files: [big] },
    });

    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain("5 MiB");
    expect(screen.queryByAltText("Receipt preview")).toBeNull();
    expect(mocks.ocrReceipt).not.toHaveBeenCalled();
  });

  it("requires the transaction currency to match the selected account", async () => {
    renderPage();
    await chooseImage(imageFile());
    await extractReceipt();
    expect(await screen.findByRole("option", { name: /Everyday/ })).toBeTruthy();

    fireEvent.change(screen.getByLabelText("Currency"), {
      target: { value: "USD" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Create transaction" }));

    expect(
      await screen.findByText("Transaction currency must match the account currency."),
    ).toBeTruthy();
    expect(mocks.createTransaction).not.toHaveBeenCalled();
  });

  it("shows a server-only notice for a local desktop profile", () => {
    mocks.mode = "local";
    renderPage();

    expect(screen.getByText("Receipt OCR is not available in local mode")).toBeTruthy();
    expect(screen.getByText(/keeps working without receipt OCR/)).toBeTruthy();
    expect(screen.queryByText(/Connect Fin to a server/)).toBeNull();
    expect(screen.queryByLabelText("Receipt image")).toBeNull();
    expect(mocks.accounts).not.toHaveBeenCalled();
    expect(mocks.ocrReceipt).not.toHaveBeenCalled();
  });

  it("prefills the suggested category and warns about duplicate transactions", async () => {
    mocks.ocrReceipt.mockResolvedValue({
      ...ocrResponse,
      suggested_category_id: groceries.id,
      suggested_category_name: groceries.name,
      suggested_category_confidence: 95,
      suggested_category_source: "rule",
      duplicate_transactions: [transaction],
    });
    renderPage();
    await chooseImage(imageFile());

    fireEvent.click(screen.getByRole("button", { name: "Extract receipt" }));
    expect(await screen.findByText("Possible duplicate transaction")).toBeTruthy();
    expect(screen.getByText(/Mock Merchant · 2026-01-15/)).toBeTruthy();
    expect((screen.getByLabelText("Category") as HTMLSelectElement).value).toBe(
      groceries.id,
    );
    expect(screen.getByText(/Suggested category: Groceries/)).toBeTruthy();
  });
});

describe("ReceiptsPage transfer direction", () => {
  it("prefills Type from OCR direction and saves a received transfer as income", async () => {
    vi.clearAllMocks();
    mocks.mode = "server";
    mocks.accounts.mockResolvedValue([account]);
    mocks.expenseCategories.mockResolvedValue([groceries]);
    mocks.ocrReceipt.mockResolvedValue({
      ...ocrResponse,
      merchant: "BANCO DE VENEZUELA",
      amount_minor: 15000,
      direction: "income",
    });
    mocks.createTransaction.mockResolvedValue({
      ...transaction,
      amount_minor: 15000,
      counterparty: "BANCO DE VENEZUELA",
    });
    renderPage();
    await chooseImage(imageFile());
    fireEvent.click(screen.getByRole("button", { name: "Extract receipt" }));
    expect(await screen.findByDisplayValue("BANCO DE VENEZUELA")).toBeTruthy();
    expect((screen.getByLabelText("Type") as HTMLSelectElement).value).toBe("income");

    fireEvent.click(screen.getByRole("button", { name: "Create transaction" }));
    await waitFor(() => expect(mocks.createTransaction).toHaveBeenCalledTimes(1));
    expect(mocks.createTransaction.mock.calls[0]?.[0]).toMatchObject({
      amount_minor: 15000,
      counterparty: "BANCO DE VENEZUELA",
      currency: "EUR",
    });
    expect(await screen.findByText(/Transaction saved for BANCO DE VENEZUELA/)).toBeTruthy();
  });
});
