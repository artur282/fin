import { MAX_FILE_BYTES } from "./constants";
import type { ImportMappingInput } from "./types";

/** The server rejects import bodies above the shared file cap; fail fast before reading one. */
export const MAX_IMPORT_BYTES = MAX_FILE_BYTES;

export type ImportFileKind = "csv" | "pdf" | "other";

/** Classify a filename by its case-insensitive extension. */
export function fileKind(filename: string): ImportFileKind {
  const lower = filename.toLowerCase();
  if (lower.endsWith(".csv")) return "csv";
  if (lower.endsWith(".pdf")) return "pdf";
  return "other";
}

/** Chunk size for the binary-to-base64 conversion; keeps the argument list small. */
const BASE64_CHUNK_BYTES = 0x8000;

/**
 * Encode a file as standard base64 without spreading a large Uint8Array into
 * String.fromCharCode, which would overflow the call stack on multi-MiB PDFs.
 */
export async function readFileAsBase64(file: File): Promise<string> {
  const bytes = new Uint8Array(await file.arrayBuffer());
  let binary = "";
  for (let offset = 0; offset < bytes.length; offset += BASE64_CHUNK_BYTES) {
    const chunk = bytes.subarray(offset, offset + BASE64_CHUNK_BYTES);
    binary += String.fromCharCode(...chunk);
  }
  return btoa(binary);
}

export interface ImportMappingForm {
  delimiter: string;
  dateColumn: string;
  amountColumn: string;
  descriptionColumn: string;
  counterpartyColumn: string;
  currencyColumn: string;
  externalIdColumn: string;
  dateFormat: string;
}

export const DEFAULT_IMPORT_MAPPING_FORM: ImportMappingForm = {
  delimiter: ",",
  dateColumn: "date",
  amountColumn: "amount",
  descriptionColumn: "",
  counterpartyColumn: "",
  currencyColumn: "",
  externalIdColumn: "",
  dateFormat: "%Y-%m-%d",
};

function optionalColumn(value: string): string | null {
  const trimmed = value.trim();
  return trimmed === "" ? null : trimmed;
}

/**
 * Turn the mapping form into the API payload: trimmed column names, explicit
 * nulls for unused optional columns and a validated single-character delimiter.
 */
export function buildImportMapping(form: ImportMappingForm): ImportMappingInput {
  const dateColumn = form.dateColumn.trim();
  if (!dateColumn) {
    throw new Error("Date column is required.");
  }
  const amountColumn = form.amountColumn.trim();
  if (!amountColumn) {
    throw new Error("Amount column is required.");
  }
  const dateFormat = form.dateFormat.trim();
  if (!dateFormat) {
    throw new Error("Date format is required.");
  }
  const delimiter = form.delimiter === "" ? "," : form.delimiter;
  if (delimiter.length !== 1 || delimiter === '"' || delimiter === "\r" || delimiter === "\n") {
    throw new Error("Delimiter must be a single printable character.");
  }

  return {
    delimiter,
    date_column: dateColumn,
    amount_column: amountColumn,
    description_column: optionalColumn(form.descriptionColumn),
    counterparty_column: optionalColumn(form.counterpartyColumn),
    currency_column: optionalColumn(form.currencyColumn),
    external_id_column: optionalColumn(form.externalIdColumn),
    date_format: dateFormat,
  };
}
