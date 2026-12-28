import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
  mode: "local" as string,
  transactions: vi.fn(),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    status: "authenticated",
    mode: mocks.mode,
    user: { id: "user-1", base_currency: "USD" },
    profile: null,
  }),
}));

vi.mock("../lib/queries", () => ({
  queryKeys: {
    transactionList: (filters: unknown) => ["transactions", "list", filters],
    accounts: ["accounts"],
    categories: ["categories"],
  },
  useAccounts: () => ({ data: [] }),
  useCategories: () => ({ data: [] }),
}));

vi.mock("../lib/api", () => ({
  api: {
    transactions: mocks.transactions,
    createTransaction: vi.fn(),
    updateTransaction: vi.fn(),
    deleteTransaction: vi.fn(),
    createTransfer: vi.fn(),
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

import { TransactionsPage } from "./TransactionsPage";

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <TransactionsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("TransactionsPage transfers", () => {
  beforeEach(() => {
    mocks.mode = "local";
    mocks.transactions.mockReset();
    mocks.transactions.mockResolvedValue({ items: [], next_cursor: null });
  });

  afterEach(() => {
    cleanup();
  });

  it("replaces the transfer form with a notice in a device-only profile", async () => {
    renderPage();

    expect(
      await screen.findByText("Transfers are not available in a device-only profile yet."),
    ).toBeTruthy();
    expect(screen.queryByLabelText("Transfer description")).toBeNull();
  });

  it("keeps the transfer form for a server profile", async () => {
    mocks.mode = "server";
    renderPage();

    expect(await screen.findByLabelText("Transfer description")).toBeTruthy();
    expect(
      screen.queryByText("Transfers are not available in a device-only profile yet."),
    ).toBeNull();
  });
});
