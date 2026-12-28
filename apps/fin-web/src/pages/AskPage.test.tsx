import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { AIAskResponse, AIProposedAction, PlannedEvent, Transaction } from "../lib/types";

const mocks = vi.hoisted(() => ({
  aiStatus: vi.fn(),
  aiProviders: vi.fn(),
  askAI: vi.fn(),
  createTransaction: vi.fn(),
  createPlannedEvent: vi.fn(),
  createSubscription: vi.fn(),
  createGoal: vi.fn(),
  createBudget: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    aiStatus: mocks.aiStatus,
    aiProviders: mocks.aiProviders,
    askAI: mocks.askAI,
    createTransaction: mocks.createTransaction,
    createPlannedEvent: mocks.createPlannedEvent,
    createSubscription: mocks.createSubscription,
    createGoal: mocks.createGoal,
    createBudget: mocks.createBudget,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

import { AskPage, resetAskConversation } from "./AskPage";

const answer: AIAskResponse = {
  answer: "You spent €45.00 on groceries in January.",
  insufficient_data: true,
  citations: {
    transaction_ids: ["tx-1"],
    aggregate_ids: ["month:2026-01:expenses"],
  },
  cited_transactions: [
    {
      id: "tx-1",
      account_id: "acc-1",
      date: "2026-01-10",
      amount_minor: -4500,
      currency: "EUR",
      counterparty: "Supermarket",
      description: "Weekly groceries",
      category_id: null,
      notes: null,
      source: "manual",
      external_id: null,
      version: 1,
      created_at: "2026-01-10T00:00:00Z",
      updated_at: "2026-01-10T00:00:00Z",
    },
  ],
  provider: "openai",
  model: "gpt-4o-mini",
  usage: { input_tokens: 800, output_tokens: 434, total_tokens: 1234 },
  context_summary: "Accounts: 1, current month report, budgets: 2, forecast: 6 months.",
  proposed_actions: [],
};

const draftAction: AIProposedAction = {
  kind: "create_transaction",
  direction: "expense",
  amount_minor: -1200,
  amount_formatted: "-12.00 USD",
  currency: "USD",
  account_id: "acc-1",
  account_name: "Wallet",
  date: "2026-12-24",
  counterparty: "Bodega",
  description: "Compra semanal",
  category_id: "cat-1",
  category_name: "Comida",
  name: null,
  recurrence: null,
  notes: null,
  duplicate_transactions: [
    {
      id: "tx-dup",
      account_id: "acc-1",
      date: "2026-12-24",
      amount_minor: -1200,
      currency: "USD",
      counterparty: "Bodega",
      description: null,
      category_id: null,
      notes: null,
      source: "manual",
      external_id: null,
      version: 1,
      created_at: "2026-12-24T00:00:00Z",
      updated_at: "2026-12-24T00:00:00Z",
    },
  ],
};

const createdTransaction: Transaction = {
  id: "tx-new",
  account_id: "acc-1",
  date: "2026-12-24",
  amount_minor: -1200,
  currency: "USD",
  counterparty: "Bodega",
  description: "Compra semanal",
  category_id: "cat-1",
  notes: null,
  source: "manual",
  external_id: null,
  version: 1,
  created_at: "2026-12-24T00:00:00Z",
  updated_at: "2026-12-24T00:00:00Z",
};

const plannedAction: AIProposedAction = {
  kind: "create_planned_event",
  direction: "income",
  amount_minor: 50000,
  amount_formatted: "500.00 USD",
  currency: "USD",
  account_id: "acc-1",
  account_name: "Wallet",
  date: "2027-01-01",
  counterparty: null,
  description: "Sueldo mensual",
  category_id: null,
  category_name: null,
  name: "Sueldo",
  recurrence: "monthly",
  notes: null,
  duplicate_transactions: [],
};

const createdPlanned: PlannedEvent = {
  id: "event-1",
  name: "Sueldo",
  date: "2027-01-01",
  direction: "income",
  amount_minor: 50000,
  currency: "USD",
  scenario: "base",
  status: "planned",
  include_in_projection: true,
  recurrence: "monthly",
  account_id: "acc-1",
  category_id: null,
  counterparty: null,
  notes: null,
  created_at: "2026-12-25T00:00:00Z",
  updated_at: "2026-12-25T00:00:00Z",
};

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <AskPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

async function sendMessage(text: string) {
  fireEvent.change(await screen.findByLabelText("Message"), {
    target: { value: text },
  });
  fireEvent.click(screen.getByRole("button", { name: "Send" }));
}

describe("AskPage", () => {
  beforeEach(() => {
    mocks.aiStatus.mockReset();
    mocks.aiProviders.mockReset();
    mocks.aiProviders.mockResolvedValue([]);
    mocks.askAI.mockReset();
    resetAskConversation();
    mocks.createTransaction.mockReset();
    mocks.createPlannedEvent.mockReset();
    mocks.createSubscription.mockReset();
    mocks.createGoal.mockReset();
    mocks.createBudget.mockReset();
  });

  afterEach(() => {
    cleanup();
  });

  it("shows a disabled state with a link to AI settings when no provider is available", async () => {
    mocks.aiStatus.mockResolvedValue({ available: false, providers: 0, master_key: false });
    renderPage();

    expect(await screen.findByText("AI is not available")).toBeTruthy();
    const link = screen.getByRole("link", { name: "Open AI settings" });
    expect(link.getAttribute("href")).toBe("/settings/ai");
    expect(screen.queryByLabelText("Message")).toBeNull();
  });

  it("renders an answer with its provider, citations and insufficient-data note", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI.mockResolvedValue(answer);
    renderPage();

    await sendMessage("How much did I spend on groceries?");

    expect(await screen.findByText(answer.answer)).toBeTruthy();
    expect(screen.getByText("Answer")).toBeTruthy();
    expect(screen.getByText("OpenAI · gpt-4o-mini")).toBeTruthy();
    expect(screen.getByText(/Insufficient data/)).toBeTruthy();
    expect(screen.getByText("Jan 10, 2026")).toBeTruthy();
    expect(screen.getByText("Supermarket")).toBeTruthy();
    expect(screen.getByText("-€45.00")).toBeTruthy();
    expect(screen.getByText("month:2026-01:expenses")).toBeTruthy();
    expect(screen.getByText(answer.context_summary)).toBeTruthy();
    expect(mocks.askAI.mock.calls[0]?.[0]).toEqual({
      question: "How much did I spend on groceries?",
    });
  });

  it("keeps a chat thread and sends prior turns as history", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI
      .mockResolvedValueOnce(answer)
      .mockResolvedValueOnce({ ...answer, answer: "Second answer." });
    renderPage();

    await sendMessage("First question");
    expect(await screen.findByText(answer.answer)).toBeTruthy();
    await sendMessage("Second question");

    expect(await screen.findByText("Second answer.")).toBeTruthy();
    expect(screen.getByText("First question")).toBeTruthy();
    expect(screen.getByText("Second question")).toBeTruthy();
    expect(mocks.askAI.mock.calls[1]?.[0]).toEqual({
      question: "Second question",
      history: [
        { role: "user", content: "First question" },
        { role: "assistant", content: answer.answer },
      ],
    });

    fireEvent.click(screen.getByRole("button", { name: "New chat" }));
    expect(screen.queryByText("First question")).toBeNull();
  });

  it("shows a transaction draft with a duplicate warning and confirms it", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI.mockResolvedValue({ ...answer, proposed_actions: [draftAction] });
    mocks.createTransaction.mockResolvedValue(createdTransaction);
    renderPage();

    await sendMessage("Registrá un gasto de $12 en Bodega");
    expect(await screen.findByText("Expense draft")).toBeTruthy();
    expect(screen.getByText("Bodega")).toBeTruthy();
    expect(screen.getByText("-$12.00")).toBeTruthy();
    expect(screen.getByText("Possible duplicate already in your ledger")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "Confirm" }));

    await waitFor(() =>
      expect(mocks.createTransaction).toHaveBeenCalledWith({
        account_id: "acc-1",
        date: "2026-12-24",
        amount_minor: -1200,
        currency: "USD",
        counterparty: "Bodega",
        description: "Compra semanal",
        category_id: "cat-1",
      }),
    );
    expect(await screen.findByText("Registered Bodega (-$12.00).")).toBeTruthy();
  });

  it("confirms a recurring planned event with an absolute amount", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI.mockResolvedValue({ ...answer, proposed_actions: [plannedAction] });
    mocks.createPlannedEvent.mockResolvedValue(createdPlanned);
    renderPage();

    await sendMessage("Creá mi sueldo mensual de $500");
    expect(await screen.findByText("Recurring income draft")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "Confirm" }));

    await waitFor(() =>
      expect(mocks.createPlannedEvent).toHaveBeenCalledWith({
        name: "Sueldo",
        date: "2027-01-01",
        direction: "income",
        amount_minor: 50000,
        currency: "USD",
        scenario: "base",
        recurrence: "monthly",
        include_in_projection: true,
        account_id: "acc-1",
        category_id: null,
        counterparty: null,
        notes: null,
      }),
    );
    expect(await screen.findByText('Scheduled "Sueldo" ($500.00).')).toBeTruthy();
  });

  it("dismisses a draft without calling the API", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI.mockResolvedValue({ ...answer, proposed_actions: [draftAction] });
    renderPage();

    await sendMessage("Registrá un gasto");
    expect(await screen.findByText("Expense draft")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Dismiss" }));

    expect(screen.getByText("Draft dismissed. Nothing was saved.")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Confirm" })).toBeNull();
    expect(mocks.createTransaction).not.toHaveBeenCalled();
  });

  it("uploads an attachment and sends it as base64", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI.mockResolvedValue(answer);
    renderPage();

    const file = new File(["transfer-bytes"], "transfer.png", { type: "image/png" });
    fireEvent.change(await screen.findByLabelText("Attachments"), {
      target: { files: [file] },
    });
    expect(await screen.findByText("transfer.png")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Send" }));

    await waitFor(() =>
      expect(mocks.askAI).toHaveBeenCalledWith({
        question: "",
        attachments: [
          {
            filename: "transfer.png",
            media_type: "image/png",
            data_base64: btoa("transfer-bytes"),
          },
        ],
      }),
    );
  });

  it("rejects unsupported attachment files in the browser", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    renderPage();

    const file = new File(["plain"], "notes.txt", { type: "text/plain" });
    fireEvent.change(await screen.findByLabelText("Attachments"), {
      target: { files: [file] },
    });
    expect(
      await screen.findByText("Choose a JPEG, PNG or WebP image, or a PDF."),
    ).toBeTruthy();
  });

  it("shows the API error when the question fails", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI.mockRejectedValue(new Error("ai_unavailable: no provider is configured"));
    renderPage();

    await sendMessage("Any question");

    expect(await screen.findByText("ai_unavailable: no provider is configured")).toBeTruthy();
  });

  it("shows a centered greeting with suggestions that fill the composer", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    renderPage();

    expect(
      await screen.findByText("What do you want to know about your money?"),
    ).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "How much did I spend this month?" }));
    const textarea = screen.getByLabelText("Message") as HTMLTextAreaElement;
    expect(textarea.value).toBe("How much did I spend this month?");
  });

  it("sends with Enter and keeps Shift+Enter for a new line", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI.mockResolvedValue(answer);
    renderPage();

    const textarea = (await screen.findByLabelText("Message")) as HTMLTextAreaElement;
    fireEvent.change(textarea, { target: { value: "Draft a new line" } });
    fireEvent.keyDown(textarea, { key: "Enter", shiftKey: true });
    expect(mocks.askAI).not.toHaveBeenCalled();

    fireEvent.keyDown(textarea, { key: "Enter" });
    await waitFor(() =>
      expect(mocks.askAI).toHaveBeenCalledWith({ question: "Draft a new line" }),
    );
  });

  it("lets the user pick one of the enabled providers", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 2, master_key: true });
    mocks.aiProviders.mockResolvedValue([
      {
        id: "provider-openai",
        provider: "openai",
        model: "gpt-4o-mini",
        base_url: null,
        enabled: true,
        last_used_at: null,
        last_error: null,
        created_at: "2026-12-01T00:00:00Z",
        updated_at: "2026-12-01T00:00:00Z",
      },
      {
        id: "provider-opencode",
        provider: "opencode",
        model: "deepseek-v4.1-flash",
        base_url: null,
        enabled: true,
        last_used_at: null,
        last_error: null,
        created_at: "2026-12-01T00:00:00Z",
        updated_at: "2026-12-01T00:00:00Z",
      },
      {
        id: "provider-disabled",
        provider: "anthropic",
        model: "claude",
        base_url: null,
        enabled: false,
        last_used_at: null,
        last_error: null,
        created_at: "2026-12-01T00:00:00Z",
        updated_at: "2026-12-01T00:00:00Z",
      },
    ]);
    mocks.askAI.mockResolvedValue(answer);
    renderPage();

    const select = (await screen.findByLabelText("AI provider")) as HTMLSelectElement;
    expect(Array.from(select.options).map((option) => option.value)).toEqual([
      "provider-openai",
      "provider-opencode",
    ]);
    fireEvent.change(select, { target: { value: "provider-opencode" } });
    fireEvent.change(screen.getByLabelText("Message"), { target: { value: "Hola" } });
    fireEvent.click(screen.getByRole("button", { name: "Send" }));

    await waitFor(() =>
      expect(mocks.askAI).toHaveBeenCalledWith({
        question: "Hola",
        provider_id: "provider-opencode",
      }),
    );
  });

  it("keeps the conversation when the page remounts and clears it with New chat", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI.mockResolvedValue(answer);
    const first = renderPage();
    await sendMessage("Remember this question");
    expect(await screen.findByText(answer.answer)).toBeTruthy();
    first.unmount();

    renderPage();
    expect(await screen.findByText("Remember this question")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "New chat" }));
    expect(screen.queryByText("Remember this question")).toBeNull();
    expect(
      screen.getByText("What do you want to know about your money?"),
    ).toBeTruthy();
  });

  it("removes an attached file chip from the composer", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    renderPage();

    const file = new File(["receipt-bytes"], "receipt.png", { type: "image/png" });
    fireEvent.change(await screen.findByLabelText("Attachments"), {
      target: { files: [file] },
    });
    expect(await screen.findByText("receipt.png")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Remove receipt.png" }));
    expect(screen.queryByText("receipt.png")).toBeNull();
  });

  it("confirms recurring income, goal and budget drafts through their endpoints", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    const subscriptionDraft: AIProposedAction = {
      ...draftAction,
      kind: "create_subscription",
      direction: "income",
      amount_minor: 50000,
      amount_formatted: "500.00 USD",
      counterparty: null,
      description: null,
      category_id: null,
      category_name: null,
      name: "Sueldo",
      date: "2027-01-01",
      recurrence: "monthly",
      period: null,
      duplicate_transactions: [],
    };
    const goalDraft: AIProposedAction = {
      ...subscriptionDraft,
      kind: "create_goal",
      direction: "expense",
      amount_minor: 240000,
      amount_formatted: "2400.00 USD",
      name: "Meta 2400",
      date: "2027-01-31",
      recurrence: null,
      account_id: "acc-1",
      account_name: "Wallet",
    };
    const budgetDraft: AIProposedAction = {
      ...subscriptionDraft,
      kind: "create_budget",
      direction: "expense",
      amount_minor: 6000,
      amount_formatted: "60.00 USD",
      name: null,
      date: null,
      recurrence: null,
      period: "month",
      category_id: "cat-1",
      category_name: "Comida",
    };
    mocks.askAI.mockResolvedValue({
      ...answer,
      proposed_actions: [subscriptionDraft, goalDraft, budgetDraft],
    });
    mocks.createSubscription.mockResolvedValue({
      id: "sub-1",
      merchant: "Sueldo",
      amount_minor: 50000,
      currency: "USD",
      cadence: "monthly",
      next_renewal: "2027-01-01",
      status: "confirmed",
      confidence: 100,
      direction: "income",
      version: 1,
      created_at: "2026-12-28T00:00:00Z",
      updated_at: "2026-12-28T00:00:00Z",
    });
    mocks.createGoal.mockResolvedValue({
      id: "goal-1",
      name: "Meta 2400",
      target_minor: 240000,
      currency: "USD",
      target_date: "2027-01-31",
      account_id: "acc-1",
      progress_minor: 0,
      version: 1,
      created_at: "2026-12-28T00:00:00Z",
      updated_at: "2026-12-28T00:00:00Z",
    });
    mocks.createBudget.mockResolvedValue({
      id: "budget-1",
      category_id: "cat-1",
      period: "month",
      amount_minor: 6000,
      currency: "USD",
      rollover: false,
      version: 1,
      created_at: "2026-12-28T00:00:00Z",
      updated_at: "2026-12-28T00:00:00Z",
    });
    renderPage();

    await sendMessage("Anotá mi sueldo, la meta y un presupuesto");
    expect(await screen.findByText("Recurring income draft")).toBeTruthy();
    expect(screen.getByText("Goal draft")).toBeTruthy();
    expect(screen.getByText("Budget draft")).toBeTruthy();

    const confirmButtons = screen.getAllByRole("button", { name: "Confirm" });
    fireEvent.click(confirmButtons[0] as HTMLElement);
    await waitFor(() =>
      expect(mocks.createSubscription).toHaveBeenCalledWith({
        merchant: "Sueldo",
        amount_minor: 50000,
        currency: "USD",
        cadence: "monthly",
        next_renewal: "2027-01-01",
        status: "confirmed",
        confidence: 100,
        direction: "income",
      }),
    );

    fireEvent.click(screen.getAllByRole("button", { name: "Confirm" })[0] as HTMLElement);
    await waitFor(() =>
      expect(mocks.createGoal).toHaveBeenCalledWith({
        name: "Meta 2400",
        target_minor: 240000,
        currency: "USD",
        target_date: "2027-01-31",
        account_id: "acc-1",
        priority: 100,
      }),
    );

    fireEvent.click(screen.getAllByRole("button", { name: "Confirm" })[0] as HTMLElement);
    await waitFor(() =>
      expect(mocks.createBudget).toHaveBeenCalledWith({
        category_id: "cat-1",
        period: "month",
        amount_minor: 6000,
        currency: "USD",
        rollover: false,
      }),
    );
  });
});
