/**
 * Receipt image helpers and typed OCR error extraction.
 *
 * The API accepts JPEG, PNG and WebP images up to 5 MiB and returns strict
 * receipt fields. Validation here fails fast in the browser; the server still
 * sniffs magic bytes and re-encodes the image.
 */

import type { ErrorInfo } from "./api";
import { readFileAsBase64 } from "./imports";
import { parseAmountToMinor } from "./money";

/** The API rejects receipt images above 5 MiB; fail fast before encoding one. */
export const MAX_RECEIPT_BYTES = 5 * 1024 * 1024;

export const RECEIPT_IMAGE_MIMES = [
  "image/jpeg",
  "image/png",
  "image/webp",
] as const;

export type ReceiptImageMime = (typeof RECEIPT_IMAGE_MIMES)[number];

export interface SelectedReceiptImage {
  filename: string;
  mime: ReceiptImageMime;
  base64: string;
}

export interface OcrErrorInfo extends ErrorInfo {
  code: string | null;
  needsVisionProvider: boolean;
}

const EXTENSION_MIME: Record<string, ReceiptImageMime> = {
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".png": "image/png",
  ".webp": "image/webp",
};

/**
 * Resolve the image MIME from the browser-reported type. Only when the browser
 * leaves the type empty, fall back to the file extension.
 */
export function receiptImageMime(
  file: Pick<File, "name" | "type">,
): ReceiptImageMime | null {
  const declared = file.type.toLowerCase().split(";")[0]?.trim() ?? "";
  if ((RECEIPT_IMAGE_MIMES as readonly string[]).includes(declared)) {
    return declared as ReceiptImageMime;
  }
  if (declared !== "") {
    return null;
  }
  const lower = file.name.toLowerCase();
  for (const [extension, mime] of Object.entries(EXTENSION_MIME)) {
    if (lower.endsWith(extension)) {
      return mime;
    }
  }
  return null;
}

/** The client-side problem with a chosen receipt file, or null when it fits. */
export function receiptImageError(
  file: Pick<File, "name" | "type" | "size">,
): string | null {
  if (receiptImageMime(file) === null) {
    return "Choose a JPEG, PNG or WebP image.";
  }
  if (file.size > MAX_RECEIPT_BYTES) {
    return "Images must be 5 MiB or smaller.";
  }
  return null;
}

/** Validate a receipt image and encode it as standard base64 for the OCR call. */
export async function readReceiptImage(file: File): Promise<SelectedReceiptImage> {
  const problem = receiptImageError(file);
  if (problem !== null) {
    throw new Error(problem);
  }
  const mime = receiptImageMime(file);
  if (mime === null) {
    throw new Error("Choose a JPEG, PNG or WebP image.");
  }
  return {
    filename: file.name,
    mime,
    base64: await readFileAsBase64(file),
  };
}

/**
 * Convert an edited receipt or transfer total into a signed ledger amount.
 *
 * The amount is always used as a magnitude: expenses are negative and income
 * is positive regardless of whether the user typed a minus sign.
 */
export function receiptTotalToTransactionMinor(
  total: string,
  currency: string,
  direction: "expense" | "income" = "expense",
): number {
  const amountMinor = parseAmountToMinor(total, currency);
  if (amountMinor === 0) {
    throw new Error("Amount must not be zero.");
  }
  return direction === "income" ? Math.abs(amountMinor) : -Math.abs(amountMinor);
}

function errorCode(error: unknown): string | null {
  if (typeof error !== "object" || error === null) {
    return null;
  }
  const code = (error as { code?: unknown }).code;
  return typeof code === "string" ? code : null;
}

function errorReason(error: unknown): string | null {
  if (typeof error !== "object" || error === null) {
    return null;
  }
  const details = (error as { details?: unknown }).details;
  if (typeof details !== "object" || details === null) {
    return null;
  }
  const reason = (details as { reason?: unknown }).reason;
  return typeof reason === "string" ? reason : null;
}

/** True for the API's typed "no enabled vision-capable provider" failure. */
export function isNoVisionProviderError(error: unknown): boolean {
  return errorCode(error) === "ai_unavailable" && errorReason(error) === "no_vision_provider";
}

/** Attach the typed OCR failure code and vision hint to a user-facing error. */
export function describeOcrError(error: unknown, base: ErrorInfo): OcrErrorInfo {
  return {
    message: base.message,
    requestId: base.requestId,
    code: errorCode(error),
    needsVisionProvider: isNoVisionProviderError(error),
  };
}
