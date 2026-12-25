import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { Category } from "../lib/types";

const mocks = vi.hoisted(() => ({
  categories: vi.fn(),
  createCategory: vi.fn(),
  updateCategory: vi.fn(),
  deleteCategory: vi.fn(),
}));

vi.mock("../lib/api", () => ({
  api: {
    categories: mocks.categories,
    createCategory: mocks.createCategory,
    updateCategory: mocks.updateCategory,
    deleteCategory: mocks.deleteCategory,
  },
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

import { CategoriesPage } from "./CategoriesPage";

const category: Category = {
  id: "cat-1",
  parent_id: null,
  name: "Comida",
  kind: "expense",
  color: null,
  bucket: null,
  version: 1,
  created_at: "2026-01-01T00:00:00Z",
  updated_at: "2026-01-01T00:00:00Z",
};

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <CategoriesPage />
    </QueryClientProvider>,
  );
}

describe("CategoriesPage", () => {
  beforeEach(() => {
    mocks.categories.mockReset();
    mocks.createCategory.mockReset();
    mocks.updateCategory.mockReset();
    mocks.deleteCategory.mockReset();
    mocks.categories.mockResolvedValue([category]);
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  it("creates a category with kind and bucket", async () => {
    mocks.categories.mockResolvedValue([]);
    mocks.createCategory.mockResolvedValue({
      ...category,
      id: "cat-2",
      name: "Sueldo",
      kind: "income",
    });
    renderPage();
    await screen.findByText("No categories yet");

    fireEvent.change(screen.getByLabelText("Name"), { target: { value: "Sueldo" } });
    fireEvent.change(screen.getByLabelText("Kind"), { target: { value: "income" } });
    fireEvent.change(screen.getByLabelText("Bucket"), { target: { value: "needs" } });
    fireEvent.click(screen.getByRole("button", { name: "Add category" }));

    await waitFor(() =>
      expect(mocks.createCategory).toHaveBeenCalledWith({
        name: "Sueldo",
        kind: "income",
        bucket: "needs",
      }),
    );
  });

  it("renames a category and changes its bucket", async () => {
    mocks.updateCategory.mockResolvedValue({
      ...category,
      name: "Alimentación",
      bucket: "needs",
    });
    renderPage();
    await screen.findByText("Comida");

    fireEvent.click(screen.getByRole("button", { name: "Edit" }));
    // The edit form renders first; the "New category" form also has Name/Kind/Bucket.
    fireEvent.change(screen.getAllByLabelText("Name")[0], {
      target: { value: "Alimentación" },
    });
    fireEvent.change(screen.getAllByLabelText("Bucket")[0], {
      target: { value: "needs" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save" }));

    await waitFor(() =>
      expect(mocks.updateCategory).toHaveBeenCalledWith("cat-1", {
        name: "Alimentación",
        kind: "expense",
        bucket: "needs",
      }),
    );
  });

  it("shows the API error when a category in use cannot be deleted", async () => {
    vi.spyOn(window, "confirm").mockReturnValue(true);
    mocks.deleteCategory.mockRejectedValue(new Error("category is in use"));
    renderPage();
    await screen.findByText("Comida");

    fireEvent.click(screen.getByRole("button", { name: "Delete" }));

    expect(await screen.findByText("category is in use")).toBeTruthy();
    expect(mocks.deleteCategory).toHaveBeenCalledWith("cat-1");
  });
});
