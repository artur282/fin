import { useState, type FormEvent } from "react";
import { Link } from "react-router-dom";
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
import { AI_PROVIDERS, providerLabel, providerRequiresApiKey } from "../lib/ai";
import { formatDateTime } from "../lib/format";
import { defaultModelFor } from "../lib/onboarding";
import { queryKeys, useAIProviders, useAIStatus } from "../lib/queries";
import type {
  AIProvider,
  AIProviderCreateInput,
  AIProviderName,
  AIProviderTest,
} from "../lib/types";

interface ProviderForm {
  provider: AIProviderName;
  model: string;
  api_key: string;
  base_url: string;
  enabled: boolean;
}

function emptyForm(): ProviderForm {
  return {
    provider: "opencode",
    model: defaultModelFor("opencode"),
    api_key: "",
    base_url: "",
    enabled: true,
  };
}

function ProviderCard({
  provider,
  testResult,
  onTest,
  onRemove,
  testPending,
  removePending,
}: {
  provider: AIProvider;
  testResult: AIProviderTest | undefined;
  onTest: () => void;
  onRemove: () => void;
  testPending: boolean;
  removePending: boolean;
}) {
  const label = providerLabel(provider.provider);

  return (
    <li className="border-2 border-[#111] p-3 sm:p-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <p className="text-sm font-semibold text-slate-900">{label}</p>
            <Badge tone={provider.enabled ? "success" : "neutral"}>
              {provider.enabled ? "Enabled" : "Disabled"}
            </Badge>
          </div>
          <p className="mt-0.5 break-all text-sm text-slate-700">
            {provider.model}
            {provider.base_url ? ` · ${provider.base_url}` : ""}
          </p>
          <p className="mt-0.5 text-xs text-slate-500">
            {provider.last_used_at
              ? `Last used ${formatDateTime(provider.last_used_at)}`
              : "Never used"}
          </p>
          <p
            className={`mt-0.5 text-xs ${
              provider.last_error ? "text-red-700" : "text-slate-500"
            }`}
          >
            {provider.last_error
              ? `Last error: ${provider.last_error}`
              : "No recorded errors."}
          </p>
          {testResult ? (
            <p
              role="status"
              className={`mt-1 text-xs font-medium ${
                testResult.ok ? "text-[#0a6b3d]" : "text-[#c7261b]"
              }`}
            >
              {testResult.message}
            </p>
          ) : null}
        </div>
        <div className="flex items-center gap-2">
          <Button
            variant="secondary"
            aria-label={`Test ${label}`}
            onClick={onTest}
            disabled={testPending}
          >
            Test
          </Button>
          <Button
            variant="danger"
            aria-label={`Remove ${label}`}
            onClick={onRemove}
            disabled={removePending}
          >
            Remove
          </Button>
        </div>
      </div>
    </li>
  );
}

export function AISettingsPage() {
  const queryClient = useQueryClient();
  const statusQuery = useAIStatus();
  const providersQuery = useAIProviders();

  const [form, setForm] = useState<ProviderForm>(emptyForm);
  const [formError, setFormError] = useState<ErrorInfo | null>(null);
  const [savedMessage, setSavedMessage] = useState<string | null>(null);
  const [actionError, setActionError] = useState<ErrorInfo | null>(null);
  const [testResults, setTestResults] = useState<Record<string, AIProviderTest>>({});

  const createMutation = useMutation({
    mutationFn: api.createAIProvider,
    onSuccess: (created) => {
      setForm(emptyForm());
      setFormError(null);
      setSavedMessage(`Provider "${providerLabel(created.provider)}" saved.`);
      void queryClient.invalidateQueries({ queryKey: queryKeys.aiProviders });
      void queryClient.invalidateQueries({ queryKey: queryKeys.aiStatus });
    },
    onError: (error) => {
      setSavedMessage(null);
      setFormError(describeError(error));
    },
  });

  const testMutation = useMutation({
    mutationFn: api.testAIProvider,
    onSuccess: (result, id) => {
      setActionError(null);
      setTestResults((previous) => ({ ...previous, [id]: result }));
      void queryClient.invalidateQueries({ queryKey: queryKeys.aiProviders });
      void queryClient.invalidateQueries({ queryKey: queryKeys.aiStatus });
    },
    onError: (error) => {
      setActionError(describeError(error));
    },
  });

  const deleteMutation = useMutation({
    mutationFn: api.deleteAIProvider,
    onSuccess: () => {
      setActionError(null);
      void queryClient.invalidateQueries({ queryKey: queryKeys.aiProviders });
      void queryClient.invalidateQueries({ queryKey: queryKeys.aiStatus });
    },
    onError: (error) => {
      setActionError(describeError(error));
    },
  });

  const status = statusQuery.data;
  const providers = providersQuery.data ?? [];
  const masterKeyMissing = status?.master_key === false;
  const isLocal = status?.local === true;
  const needsApiKey = providerRequiresApiKey(form.provider);

  const queryError = statusQuery.error ?? providersQuery.error ?? null;
  const queryErrorInfo = queryError ? describeError(queryError) : null;

  function handleProviderChange(next: AIProviderName) {
    setForm((previous) => ({
      ...previous,
      provider: next,
      model: defaultModelFor(next),
      api_key: next === "mock" ? "" : previous.api_key,
    }));
  }

  function handleTest(provider: AIProvider) {
    setActionError(null);
    testMutation.mutate(provider.id);
  }

  function handleRemove(provider: AIProvider) {
    const confirmed = window.confirm(
      `Remove the ${providerLabel(provider.provider)} provider? Its stored key is deleted too.`,
    );
    if (!confirmed) {
      return;
    }
    setActionError(null);
    deleteMutation.mutate(provider.id);
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setSavedMessage(null);
    setFormError(null);

    const model = form.model.trim();
    if (model === "") {
      setFormError({ message: "Model is required.", requestId: null });
      return;
    }
    if (needsApiKey && masterKeyMissing) {
      setFormError({
        message:
          "FIN_MASTER_KEY is not configured on the server, so real providers cannot be added.",
        requestId: null,
      });
      return;
    }
    const apiKey = form.api_key.trim();
    if (needsApiKey && apiKey === "") {
      setFormError({ message: "API key is required for this provider.", requestId: null });
      return;
    }
    const baseUrl = form.base_url.trim();
    if (baseUrl !== "" && !/^https?:\/\//.test(baseUrl)) {
      setFormError({
        message: "Base URL must start with http:// or https://.",
        requestId: null,
      });
      return;
    }

    const input: AIProviderCreateInput = {
      provider: form.provider,
      model,
      enabled: form.enabled,
    };
    if (needsApiKey) {
      input.api_key = apiKey;
    }
    if (baseUrl !== "") {
      input.base_url = baseUrl;
    }
    createMutation.mutate(input);
  }

  return (
    <>
      <PageHeader
        title="AI settings"
        description={
          isLocal
            ? "Configure the providers used by Ask. Keys are stored in the OS keyring on this device and never returned."
            : "Configure the providers used by Ask and receipt OCR. Keys are encrypted on the server and never returned."
        }
        actions={
          <Link to="/settings" className="inline-flex min-h-6 items-center pointer-coarse:min-h-11 text-[11px] font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]">
            Back to settings
          </Link>
        }
      />

      {queryErrorInfo ? (
        <div className="mb-4">
          <ErrorBanner
            message={queryErrorInfo.message}
            requestId={queryErrorInfo.requestId}
          />
        </div>
      ) : null}

      {actionError ? (
        <div className="mb-4">
          <ErrorBanner message={actionError.message} requestId={actionError.requestId} />
        </div>
      ) : null}

      <div className="space-y-4">
        <Card
          title="Availability"
          description={
            isLocal
              ? "Fin keeps working without a provider; Ask is optional on this device."
              : "Fin keeps working without a provider; Ask and receipt OCR are optional."
          }
        >
          <p className="mb-4 text-xs text-slate-500">
            {isLocal
              ? "Ask runs on this device with the configured provider. No server is required."
              : "Receipt and scanned-PDF OCR require a vision-capable provider (OpenAI, Anthropic, Gemini, OpenRouter, OpenCode or the mock provider)."}
          </p>
          {statusQuery.isPending ? (
            <Spinner label="Checking AI availability" />
          ) : status ? (
            <>
              <dl className="grid gap-4 sm:grid-cols-3">
                <div>
                  <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                    Ask
                  </dt>
                  <dd className="mt-1">
                    <Badge tone={status.available ? "success" : "warning"}>
                      {status.available ? "Available" : "Unavailable"}
                    </Badge>
                  </dd>
                </div>
                <div>
                  <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                    Enabled providers
                  </dt>
                  <dd className="mt-1 text-sm text-slate-900">{status.providers}</dd>
                </div>
                {!isLocal ? (
                  <div>
                    <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                      Master key
                    </dt>
                    <dd className="mt-1">
                      <Badge tone={status.master_key ? "success" : "warning"}>
                        {status.master_key ? "Configured" : "Missing"}
                      </Badge>
                    </dd>
                  </div>
                ) : null}
              </dl>
              {masterKeyMissing ? (
                <p className="mt-4 rounded-md border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900">
                  FIN_MASTER_KEY is not configured on the server. Only the mock provider can be
                  added until it is set.
                </p>
              ) : null}
            </>
          ) : (
            <EmptyState
              title="Status unavailable"
              description="The API did not return an AI status."
            />
          )}
        </Card>

        <Card
          title="Providers"
          description="Test a provider to check its credentials. Removing a provider also deletes its stored key."
        >
          {providersQuery.isLoading ? (
            <Spinner label="Loading AI providers" />
          ) : providers.length === 0 ? (
            <EmptyState
              title="No AI providers configured"
              description="Add a provider below to enable Ask."
            />
          ) : (
            <ul className="space-y-3">
              {providers.map((provider) => (
                <ProviderCard
                  key={provider.id}
                  provider={provider}
                  testResult={testResults[provider.id]}
                  onTest={() => handleTest(provider)}
                  onRemove={() => handleRemove(provider)}
                  testPending={
                    testMutation.isPending && testMutation.variables === provider.id
                  }
                  removePending={
                    deleteMutation.isPending && deleteMutation.variables === provider.id
                  }
                />
              ))}
            </ul>
          )}
        </Card>

        <Card
          title="Add provider"
          description={
            isLocal
              ? "The key is stored in the OS keyring on this device and never returned."
              : "The API stores the key encrypted and never returns it."
          }
        >
          <form className="grid gap-3 sm:grid-cols-2" onSubmit={handleSubmit}>
            <SelectField
              label="Provider"
              value={form.provider}
              onChange={(event) =>
                handleProviderChange(event.target.value as AIProviderName)
              }
            >
              {AI_PROVIDERS.map((option) => (
                <option
                  key={option.value}
                  value={option.value}
                  disabled={masterKeyMissing && option.value !== "mock"}
                >
                  {option.label}
                </option>
              ))}
            </SelectField>

            <TextField
              label="Model"
              required
              value={form.model}
              onChange={(event) => setForm({ ...form, model: event.target.value })}
              placeholder="Provider model identifier"
              hint="The exact model name accepted by the provider."
            />

            <TextField
              label="API key"
              type="password"
              autoComplete="new-password"
              required={needsApiKey}
              disabled={!needsApiKey}
              value={form.api_key}
              onChange={(event) => setForm({ ...form, api_key: event.target.value })}
              hint={
                needsApiKey
                  ? isLocal
                    ? "Stored in the OS keyring on this device. It is never returned and is cleared here after saving."
                    : "Encrypted on the server. It is never returned by the API and is cleared here after saving."
                  : "The mock provider does not use an API key."
              }
            />

            <TextField
              label="Base URL"
              value={form.base_url}
              onChange={(event) => setForm({ ...form, base_url: event.target.value })}
              placeholder="https://api.example.com/v1"
              hint="Optional. Must start with http:// or https://."
            />

            <label className="flex items-center gap-2 text-sm font-medium text-slate-800 pointer-coarse:min-h-11 sm:col-span-2">
              <input
                type="checkbox"
                checked={form.enabled}
                onChange={(event) => setForm({ ...form, enabled: event.target.checked })}
                className="h-6 w-6 shrink-0 rounded border-slate-300 text-teal-700"
              />
              Enabled
            </label>

            <div className="space-y-2 sm:col-span-2">
              <Button type="submit" disabled={createMutation.isPending}>
                {createMutation.isPending ? "Saving…" : "Add provider"}
              </Button>
              <ErrorBanner
                message={formError?.message ?? null}
                requestId={formError?.requestId}
              />
              {savedMessage ? (
                <p role="status" className="text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]">
                  {savedMessage}
                </p>
              ) : null}
            </div>
          </form>
        </Card>
      </div>
    </>
  );
}
