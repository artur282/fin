import { describe, expect, it } from "vitest";

import { MAX_FILE_BYTES } from "./constants";
import {
  MAX_IMPORT_BYTES,
  buildImportMapping,
  DEFAULT_IMPORT_MAPPING_FORM,
  fileKind,
  readFileAsBase64,
} from "./imports";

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
      normalize_counterparty: false,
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

describe("import size cap", () => {
  it("uses the centralized web file cap", () => {
    expect(MAX_IMPORT_BYTES).toBe(MAX_FILE_BYTES);
  });
});

describe("fileKind", () => {
  it("classifies CSV and PDF extensions case-insensitively", () => {
    expect(fileKind("statement.csv")).toBe("csv");
    expect(fileKind("STATEMENT.CSV")).toBe("csv");
    expect(fileKind("statement.PdF")).toBe("pdf");
    expect(fileKind("statement.pdf")).toBe("pdf");
    expect(fileKind("statement.txt")).toBe("other");
    expect(fileKind("statement.csv.bak")).toBe("other");
    expect(fileKind("statement")).toBe("other");
    expect(fileKind("")).toBe("other");
  });
});

describe("readFileAsBase64", () => {
  it("encodes text bytes as standard base64", async () => {
    const file = new File(["hello"], "hello.csv", { type: "text/csv" });
    expect(await readFileAsBase64(file)).toBe("aGVsbG8=");
  });

  it("returns an empty string for an empty file", async () => {
    const file = new File([], "empty.csv", { type: "text/csv" });
    expect(await readFileAsBase64(file)).toBe("");
  });

  it("encodes large binary files with chunked conversion and no stack overflow", async () => {
    const size = 300_000;
    const bytes = new Uint8Array(size);
    for (let index = 0; index < size; index += 1) {
      bytes[index] = (index * 7 + 13) % 256;
    }
    const file = new File([bytes], "statement.pdf", { type: "application/pdf" });

    const encoded = await readFileAsBase64(file);

    expect(encoded).toHaveLength(Math.ceil(size / 3) * 4);
    const decoded = atob(encoded);
    expect(decoded.length).toBe(size);
    const mismatches: number[] = [];
    for (let index = 0; index < size; index += 1) {
      if (decoded.charCodeAt(index) !== bytes[index]) {
        mismatches.push(index);
        if (mismatches.length >= 10) break;
      }
    }
    expect(mismatches).toEqual([]);
  });
});
