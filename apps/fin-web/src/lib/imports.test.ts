import { describe, expect, it } from "vitest";

import { buildImportMapping, DEFAULT_IMPORT_MAPPING_FORM } from "./imports";

describe("buildImportMapping", () => {
  it("builds the API payload from trimmed column names", () => {
    const mapping = buildImportMapping({
      ...DEFAULT_IMPORT_MAPPING_FORM,
      delimiter: ";",
      dateColumn: "  Fecha ",
      amountColumn: "Monto",
      descriptionColumn: " Detalle ",
      counterpartyColumn: "Comercio",
      currencyColumn: "",
      externalIdColumn: "  ",
      dateFormat: " %d/%m/%Y ",
    });

    expect(mapping).toEqual({
      delimiter: ";",
      date_column: "Fecha",
      amount_column: "Monto",
      description_column: "Detalle",
      counterparty_column: "Comercio",
      currency_column: null,
      external_id_column: null,
      date_format: "%d/%m/%Y",
    });
  });

  it("falls back to a comma when the delimiter is empty", () => {
    expect(buildImportMapping({ ...DEFAULT_IMPORT_MAPPING_FORM, delimiter: "" }).delimiter).toBe(
      ",",
    );
  });

  it("rejects missing required columns and formats", () => {
    expect(() => buildImportMapping({ ...DEFAULT_IMPORT_MAPPING_FORM, dateColumn: " " })).toThrow(
      /Date column/,
    );
    expect(() =>
      buildImportMapping({ ...DEFAULT_IMPORT_MAPPING_FORM, amountColumn: "" }),
    ).toThrow(/Amount column/);
    expect(() =>
      buildImportMapping({ ...DEFAULT_IMPORT_MAPPING_FORM, dateFormat: "  " }),
    ).toThrow(/Date format/);
  });

  it("rejects delimiters that are not a single printable character", () => {
    expect(() =>
      buildImportMapping({ ...DEFAULT_IMPORT_MAPPING_FORM, delimiter: ";;" }),
    ).toThrow(/Delimiter/);
    expect(() => buildImportMapping({ ...DEFAULT_IMPORT_MAPPING_FORM, delimiter: '"' })).toThrow(
      /Delimiter/,
    );
    expect(() => buildImportMapping({ ...DEFAULT_IMPORT_MAPPING_FORM, delimiter: "\n" })).toThrow(
      /Delimiter/,
    );
  });
});
