import { useEffect, useState, type FormEvent, type ReactNode } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "react-router-dom";

import {
  Button,
  Card,
  ErrorBanner,
  SelectField,
  Spinner,
  TextField,
} from "../components/ui";
import { api, describeError, type ErrorInfo } from "../lib/api";
import { AI_PROVIDERS, providerLabel, providerRequiresApiKey } from "../lib/ai";
import { useAuth } from "../lib/auth";
import {
  DEFAULT_CURRENCY,
  isValidCurrencyCode,
  normalizeCurrency,
  parseAmountToMinor,
} from "../lib/money";
import { nativeErrorMessage, nativeSetBaseCurrency } from "../lib/native";
import {
  LANGUAGES,
  ONBOARDING_COPY,
  defaultModelFor,
  languageLabel,
  normalizeLanguage,
  preferredLanguageFor,
  saveLocalOnboarding,
  type LanguageCode,
} from "../lib/onboarding";
import { queryKeys } from "../lib/queries";
import type { Account, AccountType, AIProvider, AIProviderName } from "../lib/types";

const STEP_KEYS = ["welcome", "currency", "ai", "account", "done"] as const;
type StepKey = (typeof STEP_KEYS)[number];
const LAST_STEP = STEP_KEYS.length - 1;
const ACCOUNT_TYPE_VALUES: readonly AccountType[] = [
  "checking",
  "savings",
  "cash",
  "credit_card",
  "loan",
  "other",
];

export function OnboardingPage() {
  const { mode, user, applyProfile, signOut, updateUser } = useAuth();
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  const [stepIndex, setStepIndex] = useState(0);
  const [language, setLanguage] = useState<LanguageCode>(() =>
    preferredLanguageFor(user, mode),
  );
  const [baseCurrency, setBaseCurrency] = useState(() =>
    normalizeCurrency(user?.base_currency ?? DEFAULT_CURRENCY),
  );
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<ErrorInfo | null>(null);

  // AI provider step
  const [providers, setProviders] = useState<AIProvider[] | null>(null);
  const [loadingProviders, setLoadingProviders] = useState(false);
  const [providersError, setProvidersError] = useState<ErrorInfo | null>(null);
  const [savedProvider, setSavedProvider] = useState<AIProvider | null>(null);
  const [provider, setProvider] = useState<AIProviderName>("opencode");
  const [model, setModel] = useState(() => defaultModelFor("opencode"));
  const [apiKey, setApiKey] = useState("");
  const [baseUrl, setBaseUrl] = useState("");

  // First account step
  const [accounts, setAccounts] = useState<Account[] | null>(null);
  const [loadingAccounts, setLoadingAccounts] = useState(false);
  const [accountsError, setAccountsError] = useState<ErrorInfo | null>(null);
  const [createdAccount, setCreatedAccount] = useState<Account | null>(null);
  const [accountName, setAccountName] = useState("");
  const [accountType, setAccountType] = useState<AccountType>("checking");
  const [accountCurrency, setAccountCurrency] = useState(() =>
    normalizeCurrency(user?.base_currency ?? DEFAULT_CURRENCY),
  );
  const [accountOpening, setAccountOpening] = useState("0.00");

  const copy = ONBOARDING_COPY[language];
  const stepKey: StepKey = STEP_KEYS[stepIndex] ?? "welcome";
  const stepCopy = copy.steps[stepKey];

  useEffect(() => {
    if (typeof document !== "undefined") {
      document.documentElement.lang = language;
    }
    return () => {
      if (typeof document !== "undefined") {
        document.documentElement.lang = "en";
      }
    };
  }, [language]);

  useEffect(() => {
    if (stepIndex !== 2 || mode === "local") {
      return undefined;
    }
    let active = true;
    setLoadingProviders(true);
    setProvidersError(null);
    api
      .aiProviders()
      .then((rows) => {
        if (active) {
          setProviders(rows);
        }
      })
      .catch((caught) => {
        if (active) {
          setProviders([]);
          setProvidersError(describeError(caught));
        }
      })
      .finally(() => {
        if (active) {
          setLoadingProviders(false);
        }
      });
    return () => {
      active = false;
    };
  }, [stepIndex, mode]);

  useEffect(() => {
    if (stepIndex !== 3 || mode === "local") {
      return undefined;
    }
    let active = true;
    setLoadingAccounts(true);
    setAccountsError(null);
    api
      .accounts()
      .then((rows) => {
        if (active) {
          setAccounts(rows);
        }
      })
      .catch((caught) => {
        if (active) {
          setAccounts([]);
          setAccountsError(describeError(caught));
        }
      })
      .finally(() => {
        if (active) {
          setLoadingAccounts(false);
        }
      });
    return () => {
      active = false;
    };
  }, [stepIndex, mode]);

  function goToStep(next: number) {
    setError(null);
    setStepIndex(next);
  }

  async function handleWelcomeNext() {
    if (!user) {
      return;
    }
    setError(null);
    setBusy(true);
    try {
      if (mode === "local") {
        saveLocalOnboarding(user.id, { language });
        updateUser({ ...user, preferred_language: language });
      } else {
        const updated = await api.updateMe({ preferred_language: language });
        updateUser(updated);
      }
      goToStep(1);
    } catch (caught) {
      setError(describeError(caught));
    } finally {
      setBusy(false);
    }
  }

  async function handleCurrencyNext() {
    if (!user) {
      return;
    }
    setError(null);
    const currency = normalizeCurrency(baseCurrency);
    if (!isValidCurrencyCode(currency)) {
      setError({ message: copy.currency.invalid, requestId: null });
      return;
    }
    setBusy(true);
    try {
      if (mode === "local") {
        const updatedProfile = await nativeSetBaseCurrency(currency);
        applyProfile(updatedProfile);
      } else {
        const updated = await api.updateMe({ base_currency: currency });
        updateUser(updated);
      }
      setBaseCurrency(currency);
      setAccountCurrency(currency);
      goToStep(2);
    } catch (caught) {
      if (mode === "local") {
        setError({ message: nativeErrorMessage(caught), requestId: null });
      } else {
        setError(describeError(caught));
      }
    } finally {
      setBusy(false);
    }
  }

  function handleProviderChange(next: AIProviderName) {
    setProvider(next);
    setModel(defaultModelFor(next));
    if (next === "mock") {
      setApiKey("");
    }
  }

  async function handleSaveProvider(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    const trimmedModel = model.trim();
    if (trimmedModel === "") {
      setError({ message: copy.ai.modelRequired, requestId: null });
      return;
    }
    const needsKey = providerRequiresApiKey(provider);
    const trimmedKey = apiKey.trim();
    if (needsKey && trimmedKey === "") {
      setError({ message: copy.ai.apiKeyRequired, requestId: null });
      return;
    }
    const trimmedBaseUrl = baseUrl.trim();
    if (trimmedBaseUrl !== "" && !/^https?:\/\//.test(trimmedBaseUrl)) {
      setError({ message: copy.ai.baseUrlInvalid, requestId: null });
      return;
    }
    setBusy(true);
    try {
      const input = {
        provider,
        model: trimmedModel,
        enabled: true,
        ...(needsKey ? { api_key: trimmedKey } : {}),
        ...(trimmedBaseUrl !== "" ? { base_url: trimmedBaseUrl } : {}),
      };
      const created = await api.createAIProvider(input);
      setSavedProvider(created);
      setApiKey("");
      void queryClient.invalidateQueries({ queryKey: queryKeys.aiProviders });
      void queryClient.invalidateQueries({ queryKey: queryKeys.aiStatus });
      goToStep(3);
    } catch (caught) {
      setError(describeError(caught));
    } finally {
      setBusy(false);
    }
  }

  async function handleCreateAccount(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    const name = accountName.trim();
    if (name === "") {
      setError({ message: copy.account.nameRequired, requestId: null });
      return;
    }
    const currency = normalizeCurrency(accountCurrency);
    if (!isValidCurrencyCode(currency)) {
      setError({ message: copy.account.currencyInvalid, requestId: null });
      return;
    }
    let openingBalanceMinor: number;
    try {
      openingBalanceMinor = parseAmountToMinor(accountOpening.trim() || "0", currency);
    } catch (caught) {
      setError(describeError(caught));
      return;
    }
    setBusy(true);
    try {
      const created = await api.createAccount({
        name,
        type: accountType,
        currency,
        opening_balance_minor: openingBalanceMinor,
      });
      setCreatedAccount(created);
      void queryClient.invalidateQueries({ queryKey: queryKeys.accounts });
      goToStep(4);
    } catch (caught) {
      setError(describeError(caught));
    } finally {
      setBusy(false);
    }
  }

  async function completeTour(options: { includeBaseCurrency: boolean }) {
    if (!user) {
      return;
    }
    setError(null);
    setBusy(true);
    try {
      if (mode === "local") {
        saveLocalOnboarding(user.id, { completed: true, language });
        updateUser({
          ...user,
          preferred_language: language,
          onboarding_completed: true,
          ...(options.includeBaseCurrency
            ? { base_currency: normalizeCurrency(baseCurrency) }
            : {}),
        });
      } else {
        const updated = await api.updateMe({
          onboarding_completed: true,
          preferred_language: language,
          ...(options.includeBaseCurrency ? { base_currency: baseCurrency } : {}),
        });
        updateUser(updated);
      }
      await queryClient.invalidateQueries();
      navigate("/", { replace: true });
    } catch (caught) {
      setError(describeError(caught));
    } finally {
      setBusy(false);
    }
  }

  function handleFinish() {
    void completeTour({ includeBaseCurrency: true });
  }

  function handleSkipTour() {
    void completeTour({ includeBaseCurrency: false });
  }

  const needsApiKey = providerRequiresApiKey(provider);
  const existingProviders = providers !== null && providers.length > 0;
  const existingAccounts = accounts !== null && accounts.length > 0;

  const aiSummary =
    mode === "local"
      ? copy.done.aiUnavailable
      : existingProviders
        ? copy.done.aiExisting
        : savedProvider
          ? copy.done.aiConfigured
          : copy.done.aiSkipped;

  const accountSummary =
    mode === "local"
      ? copy.done.accountLocal
      : createdAccount
        ? copy.done.accountCreated(createdAccount.name)
        : existingAccounts && accounts
          ? copy.done.accountExisting(accounts.length)
          : copy.done.accountSkipped;

  function renderFooter() {
    if (stepIndex === 0) {
      return (
        <div className="mt-6 flex justify-end border-t-2 border-[#111] pt-4">
          <Button disabled={busy} onClick={() => void handleWelcomeNext()}>
            {copy.welcome.getStarted}
          </Button>
        </div>
      );
    }
    if (stepIndex === LAST_STEP) {
      return (
        <div className="mt-6 flex flex-wrap items-center justify-between gap-3 border-t-2 border-[#111] pt-4">
          <Button variant="secondary" disabled={busy} onClick={() => goToStep(stepIndex - 1)}>
            {copy.back}
          </Button>
          <Button disabled={busy} onClick={handleFinish}>
            {busy ? copy.done.finishing : copy.done.finish}
          </Button>
        </div>
      );
    }

    let primary: ReactNode = null;
    if (stepIndex === 1) {
      primary = (
        <Button disabled={busy} onClick={() => void handleCurrencyNext()}>
          {busy ? copy.currency.saving : copy.currency.save}
        </Button>
      );
    } else if (stepIndex === 2) {
      if (mode === "local") {
        primary = (
          <Button disabled={busy} onClick={() => goToStep(3)}>
            {copy.continue}
          </Button>
        );
      } else if (loadingProviders) {
        primary = null;
      } else if (existingProviders) {
        primary = <Button onClick={() => goToStep(3)}>{copy.continue}</Button>;
      } else {
        primary = (
          <Button variant="secondary" disabled={busy} onClick={() => goToStep(3)}>
            {copy.ai.skip}
          </Button>
        );
      }
    } else if (stepIndex === 3) {
      if (mode === "local") {
        primary = (
          <Button disabled={busy} onClick={() => goToStep(4)}>
            {copy.continue}
          </Button>
        );
      } else if (loadingAccounts) {
        primary = null;
      } else if (existingAccounts || createdAccount) {
        primary = <Button onClick={() => goToStep(4)}>{copy.continue}</Button>;
      } else {
        primary = (
          <Button variant="secondary" disabled={busy} onClick={() => goToStep(4)}>
            {copy.account.skip}
          </Button>
        );
      }
    }

    return (
      <div className="mt-6 flex flex-wrap items-center justify-between gap-3 border-t-2 border-[#111] pt-4">
        <Button
          variant="secondary"
          disabled={busy}
          onClick={() => goToStep(Math.max(0, stepIndex - 1))}
        >
          {copy.back}
        </Button>
        {primary}
      </div>
    );
  }

  function renderAiStep() {
    if (mode === "local") {
      return (
        <div className="space-y-2 border-2 border-[#111] p-4">
          <p className="text-sm font-bold text-[#111]">{copy.ai.localTitle}</p>
          <p className="text-xs leading-relaxed text-[#5f5f5f]">{copy.ai.localDescription}</p>
        </div>
      );
    }
    if (loadingProviders) {
      return <Spinner label={copy.ai.loading} />;
    }
    if (providersError) {
      return (
        <div className="space-y-3">
          <ErrorBanner
            message={providersError.message}
            requestId={providersError.requestId}
          />
          <p className="text-xs text-[#5f5f5f]">{copy.steps.ai.description}</p>
        </div>
      );
    }
    if (existingProviders && providers) {
      return (
        <div className="space-y-3">
          <div>
            <p className="text-sm font-bold text-[#111]">{copy.ai.existingTitle}</p>
            <p className="mt-1 text-xs leading-relaxed text-[#5f5f5f]">
              {copy.ai.existingDescription(providers.length)}
            </p>
          </div>
          <ul className="divide-y divide-[#d8d8d8] border-2 border-[#111]">
            {providers.map((row) => (
              <li key={row.id} className="px-3 py-2 text-sm text-[#111]">
                <span className="font-semibold">{providerLabel(row.provider)}</span>
                <span className="text-[#5f5f5f]"> · {row.model}</span>
              </li>
            ))}
          </ul>
        </div>
      );
    }
    return (
      <form className="space-y-4" onSubmit={(event) => void handleSaveProvider(event)}>
        <SelectField
          label={copy.ai.providerLabel}
          value={provider}
          onChange={(event) =>
            handleProviderChange(event.target.value as AIProviderName)
          }
        >
          {AI_PROVIDERS.map((option) => (
            <option key={option.value} value={option.value}>
              {option.label}
            </option>
          ))}
        </SelectField>
        <TextField
          label={copy.ai.modelLabel}
          value={model}
          onChange={(event) => setModel(event.target.value)}
        />
        {needsApiKey ? (
          <TextField
            label={copy.ai.apiKeyLabel}
            type="password"
            autoComplete="new-password"
            value={apiKey}
            onChange={(event) => setApiKey(event.target.value)}
            hint={copy.ai.apiKeyHint}
          />
        ) : null}
        <TextField
          label={copy.ai.baseUrlLabel}
          value={baseUrl}
          placeholder="https://api.example.com/v1"
          onChange={(event) => setBaseUrl(event.target.value)}
          hint={copy.ai.baseUrlHint}
        />
        <Button type="submit" disabled={busy}>
          {busy ? copy.ai.saving : copy.ai.save}
        </Button>
      </form>
    );
  }

  function renderAccountStep() {
    if (mode === "local") {
      return (
        <div className="space-y-2 border-2 border-[#111] p-4">
          <p className="text-sm font-bold text-[#111]">{copy.account.localTitle}</p>
          <p className="text-xs leading-relaxed text-[#5f5f5f]">
            {copy.account.localDescription}
          </p>
        </div>
      );
    }
    if (loadingAccounts) {
      return <Spinner label={copy.account.loading} />;
    }
    if (accountsError) {
      return (
        <ErrorBanner message={accountsError.message} requestId={accountsError.requestId} />
      );
    }
    if (createdAccount) {
      return (
        <div className="space-y-3">
          <div>
            <p className="text-sm font-bold text-[#111]">{copy.account.existingTitle}</p>
            <p className="mt-1 text-xs leading-relaxed text-[#5f5f5f]">
              {copy.done.accountCreated(createdAccount.name)}
            </p>
          </div>
          <ul className="divide-y divide-[#d8d8d8] border-2 border-[#111]">
            <li className="px-3 py-2 text-sm text-[#111]">
              <span className="font-semibold">{createdAccount.name}</span>
              <span className="text-[#5f5f5f]"> · {createdAccount.currency}</span>
            </li>
          </ul>
        </div>
      );
    }
    if (existingAccounts && accounts) {
      return (
        <div className="space-y-3">
          <div>
            <p className="text-sm font-bold text-[#111]">{copy.account.existingTitle}</p>
            <p className="mt-1 text-xs leading-relaxed text-[#5f5f5f]">
              {copy.account.existingDescription(
                accounts.length,
                accounts.map((row) => row.name).join(", "),
              )}
            </p>
          </div>
          <ul className="divide-y divide-[#d8d8d8] border-2 border-[#111]">
            {accounts.map((row) => (
              <li key={row.id} className="px-3 py-2 text-sm text-[#111]">
                <span className="font-semibold">{row.name}</span>
                <span className="text-[#5f5f5f]"> · {row.currency}</span>
              </li>
            ))}
          </ul>
        </div>
      );
    }
    return (
      <form className="space-y-4" onSubmit={(event) => void handleCreateAccount(event)}>
        <TextField
          label={copy.account.nameLabel}
          value={accountName}
          placeholder={copy.account.namePlaceholder}
          onChange={(event) => setAccountName(event.target.value)}
        />
        <SelectField
          label={copy.account.typeLabel}
          value={accountType}
          onChange={(event) => setAccountType(event.target.value as AccountType)}
        >
          {ACCOUNT_TYPE_VALUES.map((value) => (
            <option key={value} value={value}>
              {copy.account.types[value] ?? value}
            </option>
          ))}
        </SelectField>
        <div className="grid gap-3 sm:grid-cols-2">
          <TextField
            label={copy.account.currencyLabel}
            value={accountCurrency}
            hint={copy.account.currencyHint}
            onChange={(event) => setAccountCurrency(event.target.value)}
          />
          <TextField
            label={copy.account.openingLabel}
            inputMode="decimal"
            value={accountOpening}
            hint={copy.account.openingHint}
            onChange={(event) => setAccountOpening(event.target.value)}
          />
        </div>
        <Button type="submit" disabled={busy}>
          {busy ? copy.account.creating : copy.account.create}
        </Button>
      </form>
    );
  }

  return (
    <div className="grid min-h-screen bg-white lg:grid-cols-[300px_1fr]">
      <aside className="hidden flex-col justify-between bg-[#111] p-10 text-white lg:flex">
        <div>
          <p className="text-3xl font-black tracking-[-0.05em]">
            Fin<span className="text-[#e23b2e]">.</span>
          </p>
          <p className="mt-1 text-[10px] font-bold uppercase tracking-[0.2em] text-white/60">
            {copy.brandSubtitle}
          </p>
        </div>
        <ol className="space-y-3" aria-label={copy.stepIndicator(stepIndex + 1, STEP_KEYS.length)}>
          {STEP_KEYS.map((key, index) => {
            const active = index === stepIndex;
            const completed = index < stepIndex;
            return (
              <li
                key={key}
                aria-current={active ? "step" : undefined}
                className={[
                  "flex items-center gap-3 text-[11px] font-bold uppercase tracking-[0.12em]",
                  active ? "text-white" : completed ? "text-white/70" : "text-white/35",
                ].join(" ")}
              >
                <span
                  className={[
                    "flex h-6 w-6 shrink-0 items-center justify-center border-2 text-[10px]",
                    active
                      ? "border-[#e23b2e] bg-[#e23b2e] text-white"
                      : "border-current",
                  ].join(" ")}
                >
                  {index + 1}
                </span>
                {copy.steps[key].eyebrow}
              </li>
            );
          })}
        </ol>
        <p className="text-[10px] font-bold uppercase tracking-[0.16em] text-white/60">
          Private by default. No bank connections.
        </p>
      </aside>

      <main className="flex min-h-screen items-center justify-center px-5 py-8 lg:px-12">
        <div className="w-full max-w-xl">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <p className="text-3xl font-black tracking-[-0.05em] lg:hidden">
              Fin<span className="text-[#e23b2e]">.</span>
            </p>
            <p className="text-[10px] font-bold uppercase tracking-[0.16em] text-[#c7261b]">
              {copy.stepIndicator(stepIndex + 1, STEP_KEYS.length)}
            </p>
            <button
              type="button"
              disabled={busy}
              onClick={handleSkipTour}
              className="text-[10px] font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111] disabled:text-[#8a8a8a]"
            >
              {copy.skipTour}
            </button>
          </div>

          <div className="mt-3 h-1 w-full bg-[#e6e2da]" aria-hidden="true">
            <div
              className="h-full bg-[#c7261b] transition-all"
              style={{ width: `${((stepIndex + 1) / STEP_KEYS.length) * 100}%` }}
            />
          </div>

          <Card className="mt-5">
            <p className="text-[10px] font-bold uppercase tracking-[0.2em] text-[#c7261b]">
              {stepCopy.eyebrow}
            </p>
            <h1 className="mt-2 text-3xl font-black uppercase leading-none tracking-[-0.04em] text-[#111]">
              {stepCopy.title}
            </h1>
            <p className="mt-2 text-sm leading-relaxed text-[#5f5f5f]">
              {stepCopy.description}
            </p>

            {error ? (
              <div className="mt-4">
                <ErrorBanner message={error.message} requestId={error.requestId} />
              </div>
            ) : null}

            <div className="mt-5">
              {stepKey === "welcome" ? (
                <SelectField
                  label={copy.welcome.languageLabel}
                  hint={copy.welcome.languageHint}
                  value={language}
                  onChange={(event) =>
                    setLanguage(normalizeLanguage(event.target.value))
                  }
                >
                  {LANGUAGES.map((option) => (
                    <option key={option.value} value={option.value}>
                      {option.label}
                    </option>
                  ))}
                </SelectField>
              ) : null}

              {stepKey === "currency" ? (
                <TextField
                  label={copy.currency.label}
                  hint={copy.currency.hint}
                  value={baseCurrency}
                  autoCapitalize="characters"
                  onChange={(event) => setBaseCurrency(event.target.value)}
                />
              ) : null}

              {stepKey === "ai" ? renderAiStep() : null}

              {stepKey === "account" ? renderAccountStep() : null}

              {stepKey === "done" ? (
                <dl className="grid gap-4 border-t-2 border-[#111] pt-4 sm:grid-cols-2">
                  <div>
                    <dt className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#5f5f5f]">
                      {copy.done.languageLabel}
                    </dt>
                    <dd className="mt-1 text-sm font-semibold text-[#111]">
                      {languageLabel(language)}
                    </dd>
                  </div>
                  <div>
                    <dt className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#5f5f5f]">
                      {copy.done.currencyLabel}
                    </dt>
                    <dd className="mt-1 text-sm font-semibold text-[#111]">
                      {normalizeCurrency(baseCurrency)}
                    </dd>
                  </div>
                  <div>
                    <dt className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#5f5f5f]">
                      {copy.done.aiLabel}
                    </dt>
                    <dd className="mt-1 text-sm font-semibold text-[#111]">{aiSummary}</dd>
                  </div>
                  <div>
                    <dt className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#5f5f5f]">
                      {copy.done.accountLabel}
                    </dt>
                    <dd className="mt-1 text-sm font-semibold text-[#111]">
                      {accountSummary}
                    </dd>
                  </div>
                </dl>
              ) : null}
            </div>

            {renderFooter()}
          </Card>

          <p className="mt-4 text-center text-[11px] text-[#5f5f5f]">
            <button
              type="button"
              className="font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]"
              onClick={() => void signOut()}
            >
              Sign out
            </button>
          </p>
        </div>
      </main>
    </div>
  );
}
