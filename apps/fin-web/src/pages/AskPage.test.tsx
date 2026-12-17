import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { AIAskResponse } from "../lib/types";

const mocks = vi.hoisted(() => ({
  aiStatus: vi.fn(),
  askAI: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    aiStatus: mocks.aiStatus,
    askAI: mocks.askAI,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

import { AskPage } from "./AskPage";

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

describe("AskPage", () => {
  beforeEach(() => {
    mocks.aiStatus.mockReset();
    mocks.askAI.mockReset();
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
    expect(screen.queryByLabelText("Question")).toBeNull();
  });

  it("renders an answer with its provider, citations and insufficient-data note", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI.mockResolvedValue(answer);
    renderPage();

    fireEvent.change(await screen.findByLabelText("Question"), {
      target: { value: "How much did I spend on groceries?" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Ask" }));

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

  it("shows the API error when the question fails", async () => {
    mocks.aiStatus.mockResolvedValue({ available: true, providers: 1, master_key: true });
    mocks.askAI.mockRejectedValue(new Error("ai_unavailable: no provider is configured"));
    renderPage();

    fireEvent.change(await screen.findByLabelText("Question"), {
      target: { value: "Any question" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Ask" }));

    expect(await screen.findByText("ai_unavailable: no provider is configured")).toBeTruthy();
  });
});
