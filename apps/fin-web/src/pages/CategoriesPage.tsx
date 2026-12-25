import { useMemo, useState, type FormEvent } from "react";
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
import { useCategories } from "../lib/queries";
import type { Category, CategoryCreateInput, CategoryUpdateInput } from "../lib/types";

const BUCKETS = [
  { value: "", label: "No bucket" },
  { value: "needs", label: "Needs" },
  { value: "wants", label: "Wants" },
  { value: "savings", label: "Savings" },
];

const KINDS = [
  { value: "expense", label: "Expense" },
  { value: "income", label: "Income" },
];

function bucketLabel(bucket: string | null | undefined): string {
  return BUCKETS.find((option) => option.value === (bucket ?? ""))?.label ?? "No bucket";
}

function kindLabel(kind: string): string {
  return KINDS.find((option) => option.value === kind)?.label ?? kind;
}

function isBucket(value: string): value is "needs" | "wants" | "savings" {
  return value === "needs" || value === "wants" || value === "savings";
}

interface CategoryFormState {
  name: string;
  kind: "expense" | "income";
  bucket: "" | "needs" | "wants" | "savings";
}

const EMPTY_FORM: CategoryFormState = { name: "", kind: "expense", bucket: "" };

export function CategoriesPage() {
  const queryClient = useQueryClient();
  const categoriesQuery = useCategories();
  const categories = useMemo(
    () =>
      [...(categoriesQuery.data ?? [])].sort((left, right) =>
        left.name.localeCompare(right.name),
      ),
    [categoriesQuery.data],
  );

  const [form, setForm] = useState<CategoryFormState>({ ...EMPTY_FORM });
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editForm, setEditForm] = useState<CategoryFormState>({ ...EMPTY_FORM });
  const [error, setError] = useState<ErrorInfo | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const createMutation = useMutation({
    mutationFn: (input: CategoryCreateInput) => api.createCategory(input),
    onSuccess: (category) => {
      setForm({ ...EMPTY_FORM });
      setError(null);
      setNotice(`${category.name} created.`);
      void queryClient.invalidateQueries();
    },
    onError: (caught) => {
      setNotice(null);
      setError(describeError(caught));
    },
  });

  const updateMutation = useMutation({
    mutationFn: (input: { id: string; body: CategoryUpdateInput }) =>
      api.updateCategory(input.id, input.body),
    onSuccess: (category) => {
      setEditingId(null);
      setError(null);
      setNotice(`${category.name} updated.`);
      void queryClient.invalidateQueries();
    },
    onError: (caught) => {
      setNotice(null);
      setError(describeError(caught));
    },
  });

  const deleteMutation = useMutation({
    mutationFn: (id: string) => api.deleteCategory(id),
    onSuccess: () => {
      setError(null);
      setNotice("Category deleted.");
      void queryClient.invalidateQueries();
    },
    onError: (caught) => {
      setNotice(null);
      setError(describeError(caught));
    },
  });

  function handleCreate(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    setNotice(null);
    const name = form.name.trim();
    if (!name) {
      setError({ message: "Enter a category name.", requestId: null });
      return;
    }
    createMutation.mutate({
      name,
      kind: form.kind,
      bucket: isBucket(form.bucket) ? form.bucket : null,
    });
  }

  function startEdit(category: Category) {
    setEditingId(category.id);
    setError(null);
    setNotice(null);
    setEditForm({
      name: category.name,
      kind: category.kind === "income" ? "income" : "expense",
      bucket: isBucket(category.bucket ?? "") ? (category.bucket as "needs" | "wants" | "savings") : "",
    });
  }

  function handleUpdate(event: FormEvent<HTMLFormElement>, category: Category) {
    event.preventDefault();
    setError(null);
    setNotice(null);
    const name = editForm.name.trim();
    if (!name) {
      setError({ message: "Enter a category name.", requestId: null });
      return;
    }
    updateMutation.mutate({
      id: category.id,
      body: {
        name,
        kind: editForm.kind,
        bucket: isBucket(editForm.bucket) ? editForm.bucket : null,
      },
    });
  }

  function handleDelete(category: Category) {
    const confirmed = window.confirm(`Delete category "${category.name}"?`);
    if (!confirmed) {
      return;
    }
    setError(null);
    setNotice(null);
    deleteMutation.mutate(category.id);
  }

  const queryError = categoriesQuery.error ? describeError(categoriesQuery.error) : null;

  return (
    <>
      <PageHeader
        title="Categories"
        description="Create, rename, bucket and delete the categories used by transactions, budgets and reports."
      />

      {queryError ? (
        <div className="mb-4">
          <ErrorBanner message={queryError.message} requestId={queryError.requestId} />
        </div>
      ) : null}

      {error ? (
        <div className="mb-4">
          <ErrorBanner message={error.message} requestId={error.requestId} />
        </div>
      ) : null}

      {notice ? (
        <p role="status" className="mb-4 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]">
          {notice}
        </p>
      ) : null}

      <div className="space-y-4">
        <Card
          title="All categories"
          description="Categories in use cannot be deleted; rename them or reassign the transactions first."
        >
          {categoriesQuery.isPending ? <Spinner label="Loading categories" /> : null}
          {!categoriesQuery.isPending && categories.length === 0 ? (
            <EmptyState
              title="No categories yet"
              description="Create your first expense or income category below."
            />
          ) : null}
          {categories.length > 0 ? (
            <ul className="divide-y divide-[#e3e3e3]">
              {categories.map((category) => (
                <li key={category.id} className="py-3">
                  {editingId === category.id ? (
                    <form
                      className="grid gap-3 sm:grid-cols-4"
                      onSubmit={(event) => handleUpdate(event, category)}
                    >
                      <TextField
                        label="Name"
                        required
                        maxLength={80}
                        value={editForm.name}
                        onChange={(event) =>
                          setEditForm({ ...editForm, name: event.target.value })
                        }
                      />
                      <SelectField
                        label="Kind"
                        value={editForm.kind}
                        onChange={(event) =>
                          setEditForm({
                            ...editForm,
                            kind: event.target.value === "income" ? "income" : "expense",
                          })
                        }
                      >
                        {KINDS.map((option) => (
                          <option key={option.value} value={option.value}>
                            {option.label}
                          </option>
                        ))}
                      </SelectField>
                      <SelectField
                        label="Bucket"
                        value={editForm.bucket}
                        onChange={(event) =>
                          setEditForm({
                            ...editForm,
                            bucket: isBucket(event.target.value) ? event.target.value : "",
                          })
                        }
                      >
                        {BUCKETS.map((option) => (
                          <option key={option.value} value={option.value}>
                            {option.label}
                          </option>
                        ))}
                      </SelectField>
                      <div className="flex flex-wrap items-end gap-2">
                        <Button type="submit" disabled={updateMutation.isPending}>
                          {updateMutation.isPending ? "Saving…" : "Save"}
                        </Button>
                        <Button
                          type="button"
                          variant="secondary"
                          onClick={() => setEditingId(null)}
                        >
                          Cancel
                        </Button>
                      </div>
                    </form>
                  ) : (
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="min-w-0">
                        <p className="truncate text-sm font-semibold text-[#111]">
                          {category.name}
                        </p>
                        <div className="mt-1 flex flex-wrap items-center gap-2">
                          <Badge tone={category.kind === "income" ? "success" : "neutral"}>
                            {kindLabel(category.kind)}
                          </Badge>
                          <span className="text-xs text-[#5f5f5f]">
                            {bucketLabel(category.bucket)}
                          </span>
                        </div>
                      </div>
                      <div className="flex flex-wrap gap-2">
                        <Button
                          variant="secondary"
                          onClick={() => startEdit(category)}
                          disabled={deleteMutation.isPending}
                        >
                          Edit
                        </Button>
                        <Button
                          variant="danger"
                          onClick={() => handleDelete(category)}
                          disabled={deleteMutation.isPending}
                        >
                          Delete
                        </Button>
                      </div>
                    </div>
                  )}
                </li>
              ))}
            </ul>
          ) : null}
        </Card>

        <Card title="New category" description="Buckets drive the 50/30/20 allocation on the Plan page.">
          <form className="grid gap-3 sm:grid-cols-4" onSubmit={handleCreate}>
            <TextField
              label="Name"
              required
              maxLength={80}
              value={form.name}
              onChange={(event) => setForm({ ...form, name: event.target.value })}
            />
            <SelectField
              label="Kind"
              value={form.kind}
              onChange={(event) =>
                setForm({
                  ...form,
                  kind: event.target.value === "income" ? "income" : "expense",
                })
              }
            >
              {KINDS.map((option) => (
                <option key={option.value} value={option.value}>
                  {option.label}
                </option>
              ))}
            </SelectField>
            <SelectField
              label="Bucket"
              value={form.bucket}
              onChange={(event) =>
                setForm({
                  ...form,
                  bucket: isBucket(event.target.value) ? event.target.value : "",
                })
              }
            >
              {BUCKETS.map((option) => (
                <option key={option.value} value={option.value}>
                  {option.label}
                </option>
              ))}
            </SelectField>
            <div className="flex items-end">
              <Button type="submit" disabled={createMutation.isPending}>
                {createMutation.isPending ? "Saving…" : "Add category"}
              </Button>
            </div>
          </form>
        </Card>
      </div>
    </>
  );
}
