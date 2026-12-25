/**
 * First-run onboarding helpers: language, localStorage completion state for a
 * device-only profile, and the bilingual tour copy.
 *
 * Server profiles keep language and completion on the API user; local desktop
 * profiles have no server user, so those two values live in localStorage keyed
 * by the stable profile id.
 */

import type { AIProviderName } from "./types";

export type LanguageCode = "en" | "es";

export const LANGUAGES: ReadonlyArray<{ value: LanguageCode; label: string }> = [
  { value: "en", label: "English" },
  { value: "es", label: "Español" },
];

export function normalizeLanguage(value: string | null | undefined): LanguageCode {
  return value === "es" ? "es" : "en";
}

export function languageLabel(value: LanguageCode): string {
  return value === "es" ? "Español" : "English";
}

export interface LocalOnboardingState {
  completed: boolean;
  language: LanguageCode;
}

const STORAGE_PREFIX = "fin:onboarding:";

function storageKey(profileId: string): string {
  return `${STORAGE_PREFIX}${profileId}`;
}

/** Reads the device-local onboarding state, defaulting to incomplete English. */
export function localOnboardingState(profileId: string): LocalOnboardingState {
  const fallback: LocalOnboardingState = { completed: false, language: "en" };
  try {
    if (typeof localStorage === "undefined") {
      return fallback;
    }
    const raw = localStorage.getItem(storageKey(profileId));
    if (!raw) {
      return fallback;
    }
    const parsed = JSON.parse(raw) as { completed?: unknown; language?: unknown };
    return {
      completed: parsed.completed === true,
      language: normalizeLanguage(typeof parsed.language === "string" ? parsed.language : null),
    };
  } catch {
    return fallback;
  }
}

/** Merges a partial update into the device-local onboarding state. */
export function saveLocalOnboarding(
  profileId: string,
  patch: Partial<LocalOnboardingState>,
): LocalOnboardingState {
  const next: LocalOnboardingState = { ...localOnboardingState(profileId), ...patch };
  try {
    if (typeof localStorage !== "undefined") {
      localStorage.setItem(storageKey(profileId), JSON.stringify(next));
    }
  } catch {
    // A blocked storage API must not break the flow; completion is then lost on reload.
  }
  return next;
}

/** True when the signed-in user still has to see the first-run tour. */
export function needsOnboarding(
  user: { id: string; onboarding_completed?: boolean } | null,
  mode: "browser" | "local" | "server",
): boolean {
  if (!user) {
    return false;
  }
  if (mode === "local") {
    return !localOnboardingState(user.id).completed;
  }
  // Older API fixtures and pre-onboarding snapshots omit the field: treat as done.
  return user.onboarding_completed === false;
}

/** The user's selected language, preferring device-local state for local profiles. */
export function preferredLanguageFor(
  user: { id: string; preferred_language?: string } | null,
  mode: "browser" | "local" | "server",
): LanguageCode {
  if (!user) {
    return "en";
  }
  if (mode === "local") {
    return localOnboardingState(user.id).language;
  }
  return normalizeLanguage(user.preferred_language);
}

/** Catalog default model per provider, matching packages/py-core config. */
export const DEFAULT_MODELS: Record<AIProviderName, string> = {
  mock: "mock",
  openai: "gpt-4.1-mini",
  anthropic: "claude-sonnet-4-5",
  gemini: "gemini-2.5-flash",
  openrouter: "openai/gpt-4.1-mini",
  groq: "llama-3.3-70b-versatile",
  deepseek: "deepseek-chat",
  mistral: "mistral-small-latest",
  together: "meta-llama/Llama-3.3-70B-Instruct-Turbo",
  opencode: "deepseek-v4.1-flash",
};

export function defaultModelFor(provider: AIProviderName): string {
  return DEFAULT_MODELS[provider] ?? "";
}

export interface OnboardingCopy {
  brandSubtitle: string;
  skipTour: string;
  back: string;
  continue: string;
  stepIndicator: (current: number, total: number) => string;
  steps: {
    welcome: StepCopy;
    currency: StepCopy;
    ai: StepCopy;
    account: StepCopy;
    done: StepCopy;
  };
  welcome: {
    languageLabel: string;
    languageHint: string;
    getStarted: string;
  };
  currency: {
    label: string;
    hint: string;
    invalid: string;
    save: string;
    saving: string;
  };
  ai: {
    loading: string;
    existingTitle: string;
    existingDescription: (count: number) => string;
    providerLabel: string;
    modelLabel: string;
    apiKeyLabel: string;
    apiKeyHint: string;
    baseUrlLabel: string;
    baseUrlHint: string;
    save: string;
    saving: string;
    skip: string;
    localTitle: string;
    localDescription: string;
    modelRequired: string;
    apiKeyRequired: string;
    baseUrlInvalid: string;
  };
  account: {
    loading: string;
    existingTitle: string;
    existingDescription: (count: number, names: string) => string;
    nameLabel: string;
    namePlaceholder: string;
    typeLabel: string;
    currencyLabel: string;
    currencyHint: string;
    openingLabel: string;
    openingHint: string;
    create: string;
    creating: string;
    skip: string;
    localTitle: string;
    localDescription: string;
    nameRequired: string;
    currencyInvalid: string;
    types: Record<string, string>;
  };
  done: {
    languageLabel: string;
    currencyLabel: string;
    aiLabel: string;
    accountLabel: string;
    aiConfigured: string;
    aiExisting: string;
    aiSkipped: string;
    aiUnavailable: string;
    accountCreated: (name: string) => string;
    accountExisting: (count: number) => string;
    accountSkipped: string;
    accountLocal: string;
    finish: string;
    finishing: string;
  };
}

interface StepCopy {
  eyebrow: string;
  title: string;
  description: string;
}

export const ONBOARDING_COPY: Record<LanguageCode, OnboardingCopy> = {
  en: {
    brandSubtitle: "Personal ledger",
    skipTour: "Skip tour",
    back: "Back",
    continue: "Continue",
    stepIndicator: (current, total) => `Step ${current} of ${total}`,
    steps: {
      welcome: {
        eyebrow: "Welcome",
        title: "Let's set up your ledger.",
        description:
          "A short tour to record your language, default currency, AI key and first account. Everything can be changed later in Settings.",
      },
      currency: {
        eyebrow: "Currency",
        title: "Choose your default currency",
        description:
          "Fin uses it as the default for dashboard totals, reports and cashflow conversion. It is never fixed: every account and every expense can use another currency.",
      },
      ai: {
        eyebrow: "AI assistant",
        title: "Connect your AI provider",
        description:
          "Add an API key to power Ask, receipt OCR and AI drafts. Fin works without it; you can skip and configure it later in Settings.",
      },
      account: {
        eyebrow: "First account",
        title: "Add your first account",
        description:
          "An account is where Fin tracks balances and transactions, such as a bank account, cash or a savings wallet.",
      },
      done: {
        eyebrow: "Done",
        title: "You're ready to use Fin",
        description:
          "Review your setup and finish. You can change any of this later in Settings.",
      },
    },
    welcome: {
      languageLabel: "Language",
      languageHint:
        "Used for AI answers and this tour. Other Fin screens are still in English for now.",
      getStarted: "Get started",
    },
    currency: {
      label: "Default currency",
      hint: "3-10 character code, e.g. USD, EUR or USDC. Only a default for reports and new accounts; each expense can use another currency.",
      invalid: "Enter a 3-10 character currency code.",
      save: "Save and continue",
      saving: "Saving…",
    },
    ai: {
      loading: "Checking AI providers",
      existingTitle: "AI is already configured",
      existingDescription: (count) =>
        `Your account already has ${count} AI provider${count === 1 ? "" : "s"}. Continue to keep them.`,
      providerLabel: "Provider",
      modelLabel: "Model",
      apiKeyLabel: "API key",
      apiKeyHint: "Encrypted on the server and never shown again.",
      baseUrlLabel: "Base URL (optional)",
      baseUrlHint: "Leave empty for the provider default.",
      save: "Save and continue",
      saving: "Saving…",
      skip: "Skip for now",
      localTitle: "AI needs a server connection",
      localDescription:
        "This device-only ledger keeps all data offline. Connect a server from Settings to add an AI provider and API key.",
      modelRequired: "Model is required.",
      apiKeyRequired: "API key is required for this provider.",
      baseUrlInvalid: "Base URL must start with http:// or https://.",
    },
    account: {
      loading: "Checking your accounts",
      existingTitle: "Your ledger already has accounts",
      existingDescription: (count, names) =>
        `${count} account${count === 1 ? "" : "s"} ready: ${names}. Continue to keep them.`,
      nameLabel: "Account name",
      namePlaceholder: "e.g. Everyday checking",
      typeLabel: "Account type",
      currencyLabel: "Currency",
      currencyHint: "3-10 character code, e.g. USD or USDC. Defaults to your default currency; you can use another currency for any account or expense.",
      openingLabel: "Opening balance",
      openingHint: "Current balance when you start tracking. You can leave it at 0.",
      create: "Create account and continue",
      creating: "Creating…",
      skip: "Skip for now",
      localTitle: "Starter account ready",
      localDescription:
        "Your local ledger already includes a Cash account and starter categories. Add or edit accounts on the Accounts page.",
      nameRequired: "Enter an account name.",
      currencyInvalid: "Currency must be a 3-10 character uppercase code.",
      types: {
        checking: "Checking",
        savings: "Savings",
        cash: "Cash",
        credit_card: "Credit card",
        loan: "Loan",
        other: "Other",
      },
    },
    done: {
      languageLabel: "Language",
      currencyLabel: "Default currency",
      aiLabel: "AI assistant",
      accountLabel: "First account",
      aiConfigured: "Configured",
      aiExisting: "Already configured",
      aiSkipped: "Skipped",
      aiUnavailable: "Needs a server connection",
      accountCreated: (name) => `${name} created`,
      accountExisting: (count) => `${count} account${count === 1 ? "" : "s"} ready`,
      accountSkipped: "Skipped",
      accountLocal: "Starter Cash account ready",
      finish: "Finish setup",
      finishing: "Finishing…",
    },
  },
  es: {
    brandSubtitle: "Libro personal",
    skipTour: "Saltar recorrido",
    back: "Atrás",
    continue: "Continuar",
    stepIndicator: (current, total) => `Paso ${current} de ${total}`,
    steps: {
      welcome: {
        eyebrow: "Bienvenida",
        title: "Preparemos tu libro de finanzas.",
        description:
          "Un recorrido corto para registrar tu idioma, moneda predeterminada, clave de IA y primera cuenta. Todo se puede cambiar después en Ajustes.",
      },
      currency: {
        eyebrow: "Moneda",
        title: "Elegí tu moneda predeterminada",
        description:
          "Fin la usa como valor predeterminado para los totales del panel, reportes y conversión de flujo de caja. Nunca es fija: cada cuenta y cada gasto puede usar otra moneda.",
      },
      ai: {
        eyebrow: "Asistente de IA",
        title: "Conectá tu proveedor de IA",
        description:
          "Agregá una clave API para usar Preguntar, OCR de recibos y borradores con IA. Fin funciona sin esto; podés omitirlo y configurarlo después en Ajustes.",
      },
      account: {
        eyebrow: "Primera cuenta",
        title: "Agregá tu primera cuenta",
        description:
          "Una cuenta es donde Fin registra saldos y movimientos, como una cuenta bancaria, efectivo o una billetera de ahorro.",
      },
      done: {
        eyebrow: "Listo",
        title: "Ya podés usar Fin",
        description:
          "Revisá tu configuración y terminá. Todo se puede cambiar después en Ajustes.",
      },
    },
    welcome: {
      languageLabel: "Idioma",
      languageHint:
        "Se usa para las respuestas de la IA y este recorrido. El resto de las pantallas de Fin sigue en inglés por ahora.",
      getStarted: "Empezar",
    },
    currency: {
      label: "Moneda predeterminada",
      hint: "Código de 3 a 10 caracteres, por ejemplo USD, EUR o USDC. Es solo un valor predeterminado para reportes y cuentas nuevas; cada gasto puede usar otra moneda.",
      invalid: "Ingresá un código de moneda de 3 a 10 caracteres.",
      save: "Guardar y continuar",
      saving: "Guardando…",
    },
    ai: {
      loading: "Revisando proveedores de IA",
      existingTitle: "La IA ya está configurada",
      existingDescription: (count) =>
        `Tu cuenta ya tiene ${count} proveedor${count === 1 ? "" : "es"} de IA. Continuá para conservarlo${count === 1 ? "" : "s"}.`,
      providerLabel: "Proveedor",
      modelLabel: "Modelo",
      apiKeyLabel: "Clave API",
      apiKeyHint: "Se cifra en el servidor y no se vuelve a mostrar.",
      baseUrlLabel: "URL base (opcional)",
      baseUrlHint: "Dejala vacía para usar la del proveedor.",
      save: "Guardar y continuar",
      saving: "Guardando…",
      skip: "Omitir por ahora",
      localTitle: "La IA necesita conexión con un servidor",
      localDescription:
        "Este libro solo vive en este dispositivo y mantiene todo sin conexión. Conectá un servidor desde Ajustes para agregar un proveedor de IA y su clave API.",
      modelRequired: "El modelo es obligatorio.",
      apiKeyRequired: "La clave API es obligatoria para este proveedor.",
      baseUrlInvalid: "La URL base debe empezar con http:// o https://.",
    },
    account: {
      loading: "Revisando tus cuentas",
      existingTitle: "Tu libro ya tiene cuentas",
      existingDescription: (count, names) =>
        `Hay ${count} cuenta${count === 1 ? "" : "s"} lista${count === 1 ? "" : "s"}: ${names}. Continuá para conservarlas.`,
      nameLabel: "Nombre de la cuenta",
      namePlaceholder: "ej. Cuenta diaria",
      typeLabel: "Tipo de cuenta",
      currencyLabel: "Moneda",
      currencyHint: "Código de 3 a 10 caracteres, por ejemplo USD o USDC. Se propone tu moneda predeterminada; cada cuenta o gasto puede usar otra moneda.",
      openingLabel: "Saldo inicial",
      openingHint: "Saldo actual al empezar a registrar. Podés dejarlo en 0.",
      create: "Crear cuenta y continuar",
      creating: "Creando…",
      skip: "Omitir por ahora",
      localTitle: "Cuenta inicial lista",
      localDescription:
        "Tu libro local ya incluye una cuenta Efectivo y categorías iniciales. Podés agregar o editar cuentas en la página Cuentas.",
      nameRequired: "Ingresá un nombre de cuenta.",
      currencyInvalid: "La moneda debe ser un código mayúscula de 3 a 10 caracteres.",
      types: {
        checking: "Cuenta corriente",
        savings: "Ahorro",
        cash: "Efectivo",
        credit_card: "Tarjeta de crédito",
        loan: "Préstamo",
        other: "Otra",
      },
    },
    done: {
      languageLabel: "Idioma",
      currencyLabel: "Moneda predeterminada",
      aiLabel: "Asistente de IA",
      accountLabel: "Primera cuenta",
      aiConfigured: "Configurado",
      aiExisting: "Ya configurado",
      aiSkipped: "Omitido",
      aiUnavailable: "Requiere conexión con un servidor",
      accountCreated: (name) => `${name} creada`,
      accountExisting: (count) => `${count} cuenta${count === 1 ? "" : "s"} lista${count === 1 ? "" : "s"}`,
      accountSkipped: "Omitida",
      accountLocal: "Cuenta Efectivo inicial lista",
      finish: "Terminar configuración",
      finishing: "Terminando…",
    },
  },
};
