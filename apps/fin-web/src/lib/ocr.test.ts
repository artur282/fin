import { describe, expect, it } from "vitest";

import { ApiError } from "./api";
import {
  MAX_RECEIPT_BYTES,
  describeOcrError,
  isNoVisionProviderError,
  readReceiptImage,
  receiptImageError,
  receiptImageMime,
  receiptTotalToTransactionMinor,
} from "./ocr";

describe("receipt image validation", () => {
  it("accepts JPEG, PNG and WebP files up to 5 MiB", () => {
    for (const type of ["image/jpeg", "image/png", "image/webp"]) {
      const file = new File(["x"], "receipt", { type });
      expect(receiptImageMime(file)).toBe(type);
      expect(receiptImageError(file)).toBeNull();
    }
    const exact = new File([new Uint8Array(MAX_RECEIPT_BYTES)], "receipt.png", {
      type: "image/png",
    });
    expect(receiptImageError(exact)).toBeNull();
  });

  it("rejects other MIME types and images over 5 MiB", () => {
    const gif = new File(["GIF89a"], "receipt.gif", { type: "image/gif" });
    expect(receiptImageMime(gif)).toBeNull();
    expect(receiptImageError(gif)).toBe("Choose a JPEG, PNG or WebP image.");

    const pdf = new File(["%PDF"], "receipt.pdf", { type: "application/pdf" });
    expect(receiptImageError(pdf)).toBe("Choose a JPEG, PNG or WebP image.");

    const big = new File([new Uint8Array(MAX_RECEIPT_BYTES + 1)], "receipt.png", {
      type: "image/png",
    });
    expect(receiptImageError(big)).toBe("Images must be 5 MiB or smaller.");
  });

  it("infers the MIME from the extension only when the browser leaves the type empty", () => {
    const unknownExt = new File(["x"], "receipt.jpg", { type: "" });
    expect(receiptImageMime(unknownExt)).toBe("image/jpeg");
    const conflicting = new File(["x"], "receipt.jpg", { type: "application/pdf" });
    expect(receiptImageMime(conflicting)).toBeNull();
  });

  it("reads a valid image as standard base64 with its filename and MIME", async () => {
    const file = new File(["receipt-bytes"], "receipt.png", { type: "image/png" });
    await expect(readReceiptImage(file)).resolves.toEqual({
      filename: "receipt.png",
      mime: "image/png",
      base64: btoa("receipt-bytes"),
    });
    const invalid = new File(["x"], "receipt.gif", { type: "image/gif" });
    await expect(readReceiptImage(invalid)).rejects.toThrow("JPEG, PNG or WebP");
  });
});

describe("receipt transaction amounts", () => {
  it("records positive receipt totals as negative expense amounts", () => {
    expect(receiptTotalToTransactionMinor("12.50", "EUR")).toBe(-1250);
    expect(receiptTotalToTransactionMinor("12.50", "USD")).toBe(-1250);
    expect(receiptTotalToTransactionMinor("500", "JPY")).toBe(-500);
  });

  it("keeps an explicit negative amount and rejects zero", () => {
    expect(receiptTotalToTransactionMinor("-12.50", "EUR")).toBe(-1250);
    expect(() => receiptTotalToTransactionMinor("0", "EUR")).toThrow(
      "Amount must not be zero",
    );
    expect(() => receiptTotalToTransactionMinor("abc", "EUR")).toThrow(
      /Amount must be a number/,
    );
  });
});

describe("OCR error extraction", () => {
  it("marks a typed no-vision-provider error and keeps the server message", () => {
    const error = new ApiError(
      503,
      "ai_unavailable",
      "no vision-capable AI provider is configured",
      { reason: "no_vision_provider" },
      "req-ocr",
    );
    const info = describeOcrError(error, {
      message: error.message,
      requestId: error.requestId,
    });
    expect(info).toEqual({
      message: "no vision-capable AI provider is configured",
      requestId: "req-ocr",
      code: "ai_unavailable",
      needsVisionProvider: true,
    });
    expect(isNoVisionProviderError(error)).toBe(true);
  });

  it("extracts cost-cap and invalid-input codes from plain API-shaped errors", () => {
    const cost = Object.assign(new Error("the daily AI cost cap is reached"), {
      code: "cost_cap_exceeded",
      details: { scope: "daily" },
    });
    expect(describeOcrError(cost, { message: cost.message, requestId: null })).toEqual({
      message: "the daily AI cost cap is reached",
      requestId: null,
      code: "cost_cap_exceeded",
      needsVisionProvider: false,
    });
    expect(isNoVisionProviderError(new Error("plain"))).toBe(false);
  });
});

describe("receiptTotalToTransactionMinor direction", () => {
  it("saves expenses negative and income positive", async () => {
    const { receiptTotalToTransactionMinor } = await import("./ocr");
    expect(receiptTotalToTransactionMinor("150.00", "USD", "expense")).toBe(-15000);
    expect(receiptTotalToTransactionMinor("150.00", "USD", "income")).toBe(15000);
    expect(receiptTotalToTransactionMinor("-150.00", "USD", "income")).toBe(15000);
  });
});
