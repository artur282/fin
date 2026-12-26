import { useEffect } from "react";

import { ES_DICTIONARY } from "./i18nDictionary";
import { normalizeLanguage, type LanguageCode } from "./onboarding";

const DICTIONARY = new Map(Object.entries(ES_DICTIONARY));

function normalizeKey(value: string): string {
  return value.replace(/\s+/g, " ").trim().toLowerCase();
}

function preserveCase(source: string, translated: string): string {
  const trimmed = source.trim();
  if (trimmed.length > 1 && trimmed === trimmed.toUpperCase() && /[A-ZÁÉÍÓÚÑ]/i.test(trimmed)) {
    return translated.toUpperCase();
  }
  return translated;
}

function lookupExact(key: string, source: string): string | null {
  const value = DICTIONARY.get(key);
  return value === undefined ? null : preserveCase(source, value);
}

const PATTERNS: Array<{ regex: RegExp; replace: (match: RegExpMatchArray) => string }> = [
  {
    regex: /^Showing (\d+) loaded transactions?\.$/i,
    replace: (m) =>
      `Mostrando ${m[1]} ${m[1] === "1" ? "transacción cargada" : "transacciones cargadas"}.`,
  },
  {
    regex: /^Showing (\d+) loaded transactions?$/i,
    replace: (m) =>
      `Mostrando ${m[1]} ${m[1] === "1" ? "transacción cargada" : "transacciones cargadas"}`,
  },
  {
    regex: /^Step (\d+) of (\d+) · Personal ledger$/i,
    replace: (m) => `Paso ${m[1]} de ${m[2]} · Libro personal`,
  },
  {
    regex: /^(\d+) months? left$/i,
    replace: (m) => `${m[1]} ${m[1] === "1" ? "mes restante" : "meses restantes"}`,
  },
  {
    regex: /^(\d+) days? left$/i,
    replace: (m) => `${m[1]} ${m[1] === "1" ? "día restante" : "días restantes"}`,
  },
  {
    regex: /^(\d+) accounts? ready$/i,
    replace: (m) => `${m[1]} ${m[1] === "1" ? "cuenta lista" : "cuentas listas"}`,
  },
  {
    regex: /^(\d+) active accounts$/i,
    replace: (m) => `${m[1]} ${m[1] === "1" ? "cuenta activa" : "cuentas activas"}`,
  },
  {
    regex: /^(\d+) providers?$/i,
    replace: (m) => `${m[1]} ${m[1] === "1" ? "proveedor" : "proveedores"}`,
  },
  {
    regex: /^(\d+) transactions?$/i,
    replace: (m) => `${m[1]} ${m[1] === "1" ? "transacción" : "transacciones"}`,
  },
  {
    regex: /^(\d+) anomalies?$/i,
    replace: (m) => `${m[1]} ${m[1] === "1" ? "anomalía" : "anomalías"}`,
  },
  {
    regex: /^(\d+) months?$/i,
    replace: (m) => `${m[1]} ${m[1] === "1" ? "mes" : "meses"}`,
  },
  {
    regex: /^Attachments \((\d+)\/(\d+)\)$/i,
    replace: (m) => `Adjuntos (${m[1]}/${m[2]})`,
  },
  {
    regex: /^Loading (.+)$/i,
    replace: (m) => `Cargando ${m[1].toLowerCase()}`,
  },
  {
    regex: /^Backup written:? (.+)$/i,
    replace: (m) => `Copia escrita: ${m[1]}`,
  },
  {
    regex: /^Delete "(.+)"\? This cannot be undone\.$/i,
    replace: (m) => `¿Eliminar "${m[1]}"? Esta acción no se puede deshacer.`,
  },
  {
    regex: /^Delete "(.+)"\? It has not reached the server, so it will be removed from this device\.$/i,
    replace: (m) => `¿Eliminar "${m[1]}"? No llegó al servidor, así que se quitará de este dispositivo.`,
  },
  {
    regex: /^You have (\d+) notifications?$/i,
    replace: (m) => `Tenés ${m[1]} ${m[1] === "1" ? "notificación" : "notificaciones"}`,
  },
  {
    regex: /^No account uses (.+)\. Create one first\.$/i,
    replace: (m) => `Ninguna cuenta usa ${m[1]}. Creá una primero.`,
  },
  {
    regex: /^REF (.+)$/i,
    replace: (m) => `REF. ${m[1]}`,
  },
  {
    regex: /^The server rejected (.+)$/i,
    replace: (m) => `El servidor rechazó ${m[1]}`,
  },
  {
    regex: /^Delete "(.+)"\? It has not reached the server, so it will be removed from this device\.$/i,
    replace: (m) => `¿Eliminar "${m[1]}"? No llegó al servidor, así que se quitará de este dispositivo.`,
  },
  {
    regex: /^Delete "(.+)"\? It stays in the outbox until the server confirms the delete\.$/i,
    replace: (m) => `¿Eliminar "${m[1]}"? Queda en la cola hasta que el servidor confirme la eliminación.`,
  },
  {
    regex: /^Delete "(.+)"\? This removes it from this device\.$/i,
    replace: (m) => `¿Eliminar "${m[1]}"? Esto lo quita de este dispositivo.`,
  },
  {
    regex: /^AI is already configured with (\d+) providers?\. Continue to keep them\.$/i,
    replace: (m) =>
      `La IA ya está configurada con ${m[1]} ${m[1] === "1" ? "proveedor" : "proveedores"}. Continuá para conservarla.`,
  },
  {
    regex: /^Your ledger already has (\d+) accounts?: (.+)\. Continue to keep them\.$/i,
    replace: (m) =>
      `Tu libro ya tiene ${m[1]} ${m[1] === "1" ? "cuenta" : "cuentas"}: ${m[2]}. Continuá para conservarlas.`,
  },
  {
    regex: /^Selected: (.+)$/i,
    replace: (m) => `Seleccionado: ${m[1]}`,
  },
  {
    regex: /^Last 6 months in (.+)$/i,
    replace: (m) => `Últimos 6 meses en ${m[1]}`,
  },
  {
    regex: /^Last 6 months \((.+)\)$/i,
    replace: (m) => `Últimos 6 meses (${m[1]})`,
  },
  {
    regex: /^From (\d+) transactions? in (.+)\.$/i,
    replace: (m) =>
      `De ${m[1]} ${m[1] === "1" ? "transacción" : "transacciones"} en ${m[2]}.`,
  },
  {
    regex: /^(\d+) transactions? in other currencies (?:is|are) excluded from cashflow; this dashboard shows base-currency \((.+)\) totals only\. Reports and budgets convert them with the FX rates from Settings\.$/i,
    replace: (m) =>
      `${m[1]} ${m[1] === "1" ? "transacción" : "transacciones"} en otras monedas ${m[1] === "1" ? "queda excluida" : "quedan excluidas"} del flujo de caja; este panel muestra solo totales en la moneda predeterminada (${m[2]}). Reportes y presupuestos las convierten con los tipos de cambio de Ajustes.`,
  },
  {
    regex: /^Showing the first (\d+) transactions \(pagination cap\)\. Balances and cashflow may be incomplete; the Transactions page exposes the full list with filters\.$/i,
    replace: (m) =>
      `Mostrando las primeras ${m[1]} transacciones (límite de paginación). Los saldos y el flujo de caja pueden estar incompletos; la página Transacciones muestra la lista completa con filtros.`,
  },
  {
    regex: /^Converted transactions: (\d+)$/i,
    replace: (m) => `Transacciones convertidas: ${m[1]}`,
  },
  {
    regex: /^Excluded transactions: (\d+)$/i,
    replace: (m) => `Transacciones excluidas: ${m[1]}`,
  },
  {
    regex: /^Detected (\d+) new, updated (\d+), skipped (\d+)\.$/i,
    replace: (m) => `Detectadas ${m[1]} nuevas, actualizadas ${m[2]}, omitidas ${m[3]}.`,
  },
  {
    regex: /^Save (.+)\/month to reach it by (.+)\.$/i,
    replace: (m) => `Ahorrá ${m[1]}/mes para alcanzarla el ${m[2]}.`,
  },
  {
    regex: /^Target date (.+) · (.+)$/i,
    replace: (m) => `Fecha objetivo ${m[1]} · ${m[2]}`,
  },
  {
    regex: /^Target date (.+) ·$/i,
    replace: (m) => `Fecha objetivo ${m[1]} ·`,
  },
  {
    regex: /^Priority (\d+) · Required (.+)\/month · (\d+) months? left$/i,
    replace: (m) =>
      `Prioridad ${m[1]} · Requerido ${m[2]}/mes · ${m[3]} ${m[3] === "1" ? "mes restante" : "meses restantes"}`,
  },
  {
    regex: /^Priority (\d+) · Required (.+)\/month ·$/i,
    replace: (m) => `Prioridad ${m[1]} · Requerido ${m[2]}/mes ·`,
  },
  {
    regex: /^Linked to (.+)$/i,
    replace: (m) => `Vinculada a ${m[1]}`,
  },
  {
    regex: /^Buffer over target: (.+)$/i,
    replace: (m) => `Margen sobre el objetivo: ${m[1]}`,
  },
  {
    regex: /^of (.+)$/i,
    replace: (m) => `de ${m[1]}`,
  },
  {
    regex: /^Goal "(.+)" created\.$/i,
    replace: (m) => `Meta "${m[1]}" creada.`,
  },
  {
    regex: /^Online rate (.+) → (.+) loaded for (\d{4}-\d{2}-\d{2})\.$/i,
    replace: (m) => `Tipo en línea ${m[1]} → ${m[2]} cargado para ${m[3]}.`,
  },
  {
    regex: /^Online rates for (.+) \((\d{4}-\d{2}-\d{2})\): (\d+) created, (\d+) updated, (\d+) skipped\.$/i,
    replace: (m) =>
      `Tipos en línea para ${m[1]} (${m[2]}): ${m[3]} creados, ${m[4]} actualizados, ${m[5]} omitidos.`,
  },
  {
    regex: /^No other currencies to update from (.+)\.$/i,
    replace: (m) => `No hay otras monedas para actualizar desde ${m[1]}.`,
  },
  {
    regex: /^No online rates are available for (.+) \((.+)\)\.$/i,
    replace: (m) => `No hay tipos en línea disponibles para ${m[1]} (${m[2]}).`,
  },
  {
    regex: /^No online rates are available for (.+)\.$/i,
    replace: (m) => `No hay tipos en línea disponibles para ${m[1]}.`,
  },
  {
    regex: /^No online rate is available for (.+) → (.+)\.$/i,
    replace: (m) => `No hay tipo en línea disponible para ${m[1]} → ${m[2]}.`,
  },
  {
    regex: /^(.+) rejected the API key$/i,
    replace: (m) => `${m[1]} rechazó la clave API`,
  },
  {
    regex: /^(.+) rate limit reached$/i,
    replace: (m) => `${m[1]} alcanzó el límite de solicitudes`,
  },
  {
    regex: /^(.+) is unavailable$/i,
    replace: (m) => `${m[1]} no está disponible`,
  },
  {
    regex: /^Could not reach (.+)\.$/i,
    replace: (m) => `No se pudo conectar con ${m[1]}.`,
  },
];

function translateCore(core: string): string {
  const key = normalizeKey(core);
  const exact = lookupExact(key, core);
  if (exact !== null) {
    return exact;
  }
  // Try a label or sentence without its final punctuation (: . … ! ?).
  const punctuation = /([.:!?…]+)$/.exec(core);
  if (punctuation) {
    const base = core.slice(0, -punctuation[1].length);
    const baseKey = normalizeKey(base);
    const baseTranslation = lookupExact(baseKey, base);
    if (baseTranslation !== null) {
      return baseTranslation + punctuation[1];
    }
  }
  for (const pattern of PATTERNS) {
    const match = core.match(pattern.regex);
    if (match) {
      return pattern.replace(match);
    }
  }
  // Dynamic "Label: value" fields used by cards and lists.
  const labelValue = /^([A-Za-z][A-Za-z ]{1,30}):\s+(.+)$/.exec(core);
  if (labelValue) {
    const label = lookupExact(normalizeKey(labelValue[1]), labelValue[1]);
    if (label !== null) {
      return `${label}: ${labelValue[2]}`;
    }
  }
  return core;
}

/**
 * Translates a plain UI string into the active language. English (and any
 * unknown/unsupported language) is the identity. Matching ignores case and
 * repeated whitespace, so translated uppercase buttons and formatted JSX text
 * resolve to the same dictionary entry.
 */
export function translateText(text: string, language: LanguageCode): string {
  if (language !== "es" || text.trim() === "") {
    return text;
  }
  const match = /^(\s*)([\s\S]*?)(\s*)$/.exec(text);
  if (!match) {
    return text;
  }
  const [, leading, core, trailing] = match;
  const translated = translateCore(core);
  if (translated === core) {
    return text;
  }
  return `${leading}${translated}${trailing}`;
}

let activeLanguage: LanguageCode = "en";

/** Kept in sync by App's localized routes before children render. */
export function setUILanguage(language: LanguageCode) {
  activeLanguage = normalizeLanguage(language);
}

/**
 * Translates a string using the language active for the current render. Use
 * for composed/dynamic messages whose JSX has several text nodes.
 */
export function t(text: string): string {
  return translateText(text, activeLanguage);
}

const SKIP_CHILDREN = new Set([
  "SCRIPT",
  "STYLE",
  "NOSCRIPT",
  "CODE",
  "PRE",
  "TEXTAREA",
  "INPUT",
  "SVG",
]);

const SKIP_ENTIRELY = new Set(["SCRIPT", "STYLE", "NOSCRIPT", "CODE", "PRE", "SVG"]);

const TRANSLATED_ATTRIBUTES = ["placeholder", "title", "aria-label", "alt"];

function translateAttributes(element: Element, language: LanguageCode) {
  for (const attribute of TRANSLATED_ATTRIBUTES) {
    const value = element.getAttribute(attribute);
    if (!value) continue;
    const translated = translateText(value, language);
    if (translated !== value) {
      element.setAttribute(attribute, translated);
    }
  }
}

function translateElement(element: Element, language: LanguageCode) {
  if (SKIP_ENTIRELY.has(element.tagName) || element.hasAttribute("data-no-i18n")) {
    return;
  }
  translateAttributes(element, language);
  if (SKIP_CHILDREN.has(element.tagName)) {
    return;
  }
  // Table cells hold ledger data (counterparties, descriptions, categories):
  // leave their contents untouched so user records are never rewritten.
  if (element.tagName === "TD") {
    return;
  }
  const childNodes = [...element.childNodes];
  const childElements = childNodes.filter((node) => node.nodeType === 1);
  if (childElements.length === 0) {
    const textNodes = childNodes.filter(
      (node): node is Text => node.nodeType === 3,
    );
    const populated = textNodes.filter((node) => (node.nodeValue ?? "") !== "");
    if (populated.length !== 1) {
      // Mixed literal+expression JSX produces several sibling text nodes owned
      // by React; rewriting one of them would corrupt later React updates.
      return;
    }
    const node = populated[0];
    const current = node.nodeValue ?? "";
    if (current.trim() === "") {
      return;
    }
    const translated = translateText(current, language);
    if (translated !== current) {
      node.nodeValue = translated;
    }
    return;
  }
  for (const child of childElements as Element[]) {
    translateElement(child, language);
  }
}

/**
 * Applies the dictionary to the rendered DOM for the active language. English
 * needs no DOM pass. A MutationObserver catches React updates so newly rendered
 * controls are translated too; inputs, textareas, code and table data cells are
 * skipped so user-entered ledger data is preserved.
 */
export function LocalizeDom({ language }: { language: LanguageCode }) {
  useEffect(() => {
    if (typeof document === "undefined") {
      return undefined;
    }
    const active = normalizeLanguage(language);
    document.documentElement.lang = active;
    document.title = active === "es" ? "Fin · Finanzas privadas" : "Fin";
    if (active !== "es" || !document.body) {
      return undefined;
    }

    let scheduled = false;
    const run = () => {
      scheduled = false;
      translateElement(document.body, active);
    };
    const schedule = () => {
      if (scheduled) return;
      scheduled = true;
      window.setTimeout(run, 0);
    };

    run();
    const observer = new MutationObserver(schedule);
    observer.observe(document.body, {
      childList: true,
      subtree: true,
      characterData: true,
      attributes: true,
      attributeFilter: TRANSLATED_ATTRIBUTES,
    });
    return () => {
      observer.disconnect();
    };
  }, [language]);

  return null;
}
