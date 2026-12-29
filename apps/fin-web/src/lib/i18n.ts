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
    replace: (m) => `Fecha objetivo ${m[1]} · ${translateCore(m[2])}`,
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
    regex: /^Updated online rates for ([A-Z0-9]+) \((\d{4}-\d{2}-\d{2})\): (.+)\. No online rate for (.+)\.$/i,
    replace: (m) =>
      `Tipos en línea actualizados para ${m[1]} (${m[2]}): ${m[3]}. Sin tipo en línea para ${m[4]}.`,
  },
  {
    regex: /^Updated online rates for ([A-Z0-9]+) \((\d{4}-\d{2}-\d{2})\): (.+)\.$/i,
    replace: (m) =>
      `Tipos en línea actualizados para ${m[1]} (${m[2]}): ${m[3]}.`,
  },
  {
    regex: /^No online rate for (.+)\.$/i,
    replace: (m) => `Sin tipo en línea para ${m[1]}.`,
  },
  {
    regex: /^Reports and budgets convert transactions in other currencies to ([A-Z0-9]+) using these rates\.$/i,
    replace: (m) =>
      `Los reportes y presupuestos convierten las transacciones en otras monedas a ${m[1]} usando estos tipos de cambio.`,
  },
  {
    regex: /^(\d+) earlier rates?$/i,
    replace: (m) => `${m[1]} ${m[1] === "1" ? "tipo anterior" : "tipos anteriores"}`,
  },
  {
    regex: /^Delete the rate (.+) for (.+)\?$/i,
    replace: (m) => `¿Eliminar el tipo de cambio ${m[1]} del ${m[2]}?`,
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
  {
    regex: /^(\d+)\/(\d+) characters\. The model never runs SQL and never writes to the ledger\.$/i,
    replace: (m) =>
      `${m[1]}/${m[2]} caracteres. El modelo nunca ejecuta SQL ni escribe en el libro.`,
  },
  {
    regex: /^Last used (.+)$/i,
    replace: (m) => `Último uso ${m[1]}`,
  },
  {
    regex: /^(\d+) accounts?, month (\d{4}-\d{2}), (\d+) budgets?, (\d+) subscriptions?, (\d+) recent transactions?\.(?: (\d+) drafts? proposed\.)?$/i,
    replace: (m) => {
      const count = (value: string, singular: string, plural: string) =>
        `${value} ${value === "1" ? singular : plural}`;
      let text =
        `${count(m[1], "cuenta", "cuentas")}, mes ${m[2]}, ` +
        `${count(m[3], "presupuesto", "presupuestos")}, ` +
        `${count(m[4], "suscripción", "suscripciones")}, ` +
        `${count(m[5], "transacción reciente", "transacciones recientes")}.`;
      if (m[6]) {
        text += ` ${count(m[6], "borrador propuesto", "borradores propuestos")}.`;
      }
      return text;
    },
  },
  {
    regex: /^Monthly net cashflow in ([A-Z0-9]+)\. Negative months are signal red, positive months are black\.$/i,
    replace: (m) =>
      `Flujo de caja neto mensual en ${m[1]}. Los meses negativos son rojo señal, los positivos negro.`,
  },
  {
    regex: /^Nothing was recorded in ([A-Z0-9]+) this month\. Reports only contain real transactions; nothing is estimated\.$/i,
    replace: (m) =>
      `No se registró nada en ${m[1]} este mes. Los reportes solo contienen transacciones reales; nada se estima.`,
  },
  {
    regex: /^No transactions in (\w+) (\d{4})$/i,
    replace: (m) => `Sin transacciones en ${translateMonths(m[1])} ${m[2]}`,
  },
  {
    regex: /^Only ([A-Z0-9]+) transactions are included; (\d+) transactions? in other currencies (?:is|are) excluded because no FX rate applies\.$/i,
    replace: (m) =>
      `Solo se incluyen transacciones en ${m[1]}; ${m[2]} ${m[2] === "1" ? "transacción" : "transacciones"} en otras monedas ${m[2] === "1" ? "queda excluida" : "quedan excluidas"} porque no hay tipo de cambio aplicable.`,
  },
  {
    regex: /^Converted (\d+) transactions? to ([A-Z0-9]+) using FX rates; (\d+) transactions? in other currencies (?:is|are) excluded because no FX rate applies\.$/i,
    replace: (m) =>
      `Se convirtieron ${m[1]} ${m[1] === "1" ? "transacción" : "transacciones"} a ${m[2]} con tipos de cambio; ${m[3]} ${m[3] === "1" ? "transacción" : "transacciones"} en otras monedas ${m[3] === "1" ? "queda excluida" : "quedan excluidas"} porque no hay tipo de cambio aplicable.`,
  },
  {
    regex: /^([A-Z0-9]+) → ([A-Z0-9]+) at ([0-9.]+) on (\d{4}-\d{2}-\d{2}) \((direct|reciprocal)\)$/i,
    replace: (m) =>
      `${m[1]} → ${m[2]} a ${m[3]} el ${m[4]} (${m[5].toLowerCase() === "reciprocal" ? "recíproca" : "directa"})`,
  },
  {
    regex: /^Top expense categories for (.+)$/i,
    replace: (m) => `Principales categorías de gasto de ${translateMonths(m[1])}`,
  },
  {
    regex: /^Top expense counterparts for (.+)$/i,
    replace: (m) => `Principales contrapartes de gasto de ${translateMonths(m[1])}`,
  },
  {
    regex: /^Budgets for (.+)$/i,
    replace: (m) => `Presupuestos de ${translateMonths(m[1])}`,
  },
  {
    regex: /^(Weekly|Monthly|Quarterly|Yearly|Annual) · ([A-Z0-9]+)$/i,
    replace: (m) => {
      const periods: Record<string, string> = {
        weekly: "Semanal",
        monthly: "Mensual",
        quarterly: "Trimestral",
        yearly: "Anual",
        annual: "Anual",
      };
      return `${periods[m[1].toLowerCase()] ?? m[1]} · ${m[2]}`;
    },
  },
  {
    regex: /^(.+) of (.+) spent$/i,
    replace: (m) => `${m[1]} de ${m[2]} gastados`,
  },
  {
    regex: /^(\d+)% used · (.+) remaining$/i,
    replace: (m) => `${m[1]}% usado · restante ${m[2]}`,
  },
  {
    regex: /^Suggested (.+)\/month · average (.+) over (\d+) months? \((\d+) with spending\)( · budget exists)?$/i,
    replace: (m) =>
      `Sugerido ${m[1]}/mes · promedio ${m[2]} en ${m[3]} ${m[3] === "1" ? "mes" : "meses"} (${m[4]} con gasto)${m[5] ? " · ya existe presupuesto" : ""}`,
  },
  {
    regex: /^Amounts are stored as integer minor units in ([A-Z0-9]+)\.$/i,
    replace: (m) => `Los montos se guardan como unidades menores enteras en ${m[1]}.`,
  },
  {
    regex: /^Decimal amount in ([A-Z0-9]+)\.$/i,
    replace: (m) => `Monto decimal en ${m[1]}.`,
  },
  {
    regex: /^Saving (.+)\/month to reach it by (.+)\.$/i,
    replace: (m) => `Ahorrá ${m[1]}/mes para alcanzarla el ${m[2]}.`,
  },
  {
    regex: /^Milestone name \((.+)\)$/i,
    replace: (m) => `Nombre del hito (${m[1]})`,
  },
  {
    regex: /^Milestone target \((.+)\)$/i,
    replace: (m) => `Objetivo del hito (${m[1]})`,
  },
  {
    regex: /^Milestone date \((.+)\)$/i,
    replace: (m) => `Fecha del hito (${m[1]})`,
  },
  {
    regex: /^Delete the goal "(.+)"\?$/i,
    replace: (m) => `¿Eliminar la meta "${m[1]}"?`,
  },
  {
    regex: /^Delete the budget for "(.+)"\?$/i,
    replace: (m) => `¿Eliminar el presupuesto de "${m[1]}"?`,
  },
  {
    regex: /^Delete category "(.+)"\?$/i,
    replace: (m) => `¿Eliminar la categoría "${m[1]}"?`,
  },
  {
    regex: /^Revoke "(.+)"\? Its tokens stop working immediately\.$/i,
    replace: (m) => `¿Revocar "${m[1]}"? Sus tokens dejan de funcionar de inmediato.`,
  },
  {
    regex: /^Cash · (.+)$/i,
    replace: (m) => `Efectivo · ${m[1]}`,
  },
  {
    regex: /^Cash \(([A-Z0-9]+)\)$/i,
    replace: (m) => `Efectivo (${m[1]})`,
  },
  {
    regex: /^(Checking|Savings|Cash|Credit card|Loan|Other) · (.+)$/i,
    replace: (m) => `${translateCore(m[1])} · ${m[2]}`,
  },
  {
    regex: /^(.+) created\.$/i,
    replace: (m) => `Se creó ${m[1]}.`,
  },
  {
    regex: /^Registered (.+) \((.+)\)\.$/i,
    replace: (m) => `Se registró ${m[1]} (${m[2]}).`,
  },
  {
    regex: /^The offline reader does not support (.+)$/i,
    replace: () => "Esta función no está disponible en un perfil solo de este dispositivo.",
  },
  {
    regex: /^The offline writer does not support (.+)$/i,
    replace: () => "Esta función no está disponible en un perfil solo de este dispositivo.",
  },
  {
    regex: /^(.+) of (.+)$/i,
    replace: (m) => `${m[1]} de ${m[2]}`,
  },
  {
    regex: /^Up to (\d+) images \(JPEG, PNG, WebP\) or PDFs, 5 MiB each\.$/i,
    replace: (m) => `Hasta ${m[1]} imágenes (JPEG, PNG, WebP) o PDFs de 5 MiB cada uno.`,
  },
  {
    regex: /^Up to (\d+) attachments per message\.$/i,
    replace: (m) => `Hasta ${m[1]} adjuntos por mensaje.`,
  },
  {
    regex: /^New version (v?[0-9][0-9.]*) available\.$/i,
    replace: (m) => `Nueva versión ${m[1]} disponible.`,
  },
  {
    regex: /^Version (.+) installed\. Restart Fin to use it\.$/i,
    replace: (m) => `Versión ${m[1]} instalada. Reiniciá Fin para usarla.`,
  },
  {
    regex: /^Saved recurring (income|expense) "(.+)"\.$/i,
    replace: (m) =>
      `Se guardó el ${m[1].toLowerCase() === "income" ? "ingreso" : "gasto"} recurrente "${m[2]}".`,
  },
  {
    regex: /^Saved recurring (income|expense) "(.+)" \((.+)\)\.$/i,
    replace: (m) =>
      `Se guardó el ${m[1].toLowerCase() === "income" ? "ingreso" : "gasto"} recurrente "${m[2]}" (${m[3]}).`,
  },
  {
    regex: /^Created goal "(.+)" \((.+)\)\.$/i,
    replace: (m) => `Se creó la meta "${m[1]}" (${m[2]}).`,
  },
  {
    regex: /^Created account "(.+)" \((.+)\)\.$/i,
    replace: (m) => `Se creó la cuenta "${m[1]}" (${m[2]}).`,
  },
  {
    regex: /^Created category "(.+)"\.$/i,
    replace: (m) => `Se creó la categoría "${m[1]}".`,
  },
  {
    regex: /^Created budget \((.+)\)\.$/i,
    replace: (m) => `Se creó el presupuesto (${m[1]}).`,
  },
  {
    regex: /^Delete the subscription "(.+)"\? Detected data can be re-created by running detection again\.$/i,
    replace: (m) =>
      `¿Eliminar la suscripción "${m[1]}"? Los datos detectados se pueden volver a crear ejecutando la detección de nuevo.`,
  },
  {
    regex: /^≈ (.+)\/month · (.+)\/year$/i,
    replace: (m) => `≈ ${m[1]}/mes · ${m[2]}/año`,
  },
  {
    regex: /^Next renewal (.+) · Confidence (\d+)%$/i,
    replace: (m) => `Próxima renovación ${m[1]} · Confianza ${m[2]}%`,
  },
];

const ES_MONTHS: Record<string, string> = {
  january: "enero",
  february: "febrero",
  march: "marzo",
  april: "abril",
  may: "mayo",
  june: "junio",
  july: "julio",
  august: "agosto",
  september: "septiembre",
  october: "octubre",
  november: "noviembre",
  december: "diciembre",
};

/** Replaces English month names with Spanish ones inside a formatted label. */
function translateMonths(text: string): string {
  return text.replace(/[A-Za-z]+/g, (word) => ES_MONTHS[word.toLowerCase()] ?? word);
}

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

/** The language active for renders, used by locale-aware formatters. */
export function getUILanguage(): LanguageCode {
  return activeLanguage;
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
    const populated = textNodes.filter((node) => (node.nodeValue ?? "").trim() !== "");
    if (populated.length === 0) {
      return;
    }
    // Mixed literal+expression JSX produces several sibling text nodes owned
    // by React. Translate each one in place instead of rewriting the parent:
    // a later React update replaces only its own node and the observer re-runs.
    for (const node of populated) {
      const current = node.nodeValue ?? "";
      const translated = translateText(current, language);
      if (translated !== current) {
        node.nodeValue = translated;
      }
    }
    return;
  }
  // Mixed content (icon plus label, text around an expression): translate the
  // loose text nodes that match the dictionary and recurse into elements.
  for (const node of childNodes) {
    if (node.nodeType === 3) {
      const current = node.nodeValue ?? "";
      if (current.trim() === "") {
        continue;
      }
      const translated = translateText(current, language);
      if (translated !== current) {
        node.nodeValue = translated;
      }
    }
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
