import type { ImportMappingInput } from "./types";

/** The server rejects CSV bodies above 10 MiB; fail fast before reading one. */
export const MAX_IMPORT_BYTES = 10 * 1024 * 1024;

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
