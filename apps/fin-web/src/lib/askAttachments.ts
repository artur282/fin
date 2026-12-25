/**
 * Chat attachment validation for Ask: images (receipts/transfers) and PDFs.
 * The server still validates base64, magic bytes and limits.
 */

import { readFileAsBase64 } from "./imports";
import type { AIAttachmentMediaType } from "./types";

export const MAX_ASK_ATTACHMENTS = 4;
export const MAX_ASK_ATTACHMENT_BYTES = 5 * 1024 * 1024;
export const ASK_ATTACHMENT_ACCEPT =
  "image/jpeg,image/png,image/webp,application/pdf,.jpg,.jpeg,.png,.webp,.pdf";

export interface SelectedAskAttachment {
  filename: string;
  media_type: AIAttachmentMediaType;
  data_base64: string;
}

const EXTENSION_MIME: Record<string, AIAttachmentMediaType> = {
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".png": "image/png",
  ".webp": "image/webp",
  ".pdf": "application/pdf",
};

const ALLOWED_MIMES: readonly AIAttachmentMediaType[] = [
  "image/jpeg",
  "image/png",
  "image/webp",
  "application/pdf",
];

export function askAttachmentMime(
  file: Pick<File, "name" | "type">,
): AIAttachmentMediaType | null {
  const declared = file.type.toLowerCase().split(";")[0]?.trim() ?? "";
  if ((ALLOWED_MIMES as readonly string[]).includes(declared)) {
    return declared as AIAttachmentMediaType;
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

export function askAttachmentError(
  file: Pick<File, "name" | "type" | "size">,
): string | null {
  if (askAttachmentMime(file) === null) {
    return "Choose a JPEG, PNG or WebP image, or a PDF.";
  }
  if (file.size > MAX_ASK_ATTACHMENT_BYTES) {
    return "Attachments must be 5 MiB or smaller.";
  }
  return null;
}

export async function readAskAttachment(file: File): Promise<SelectedAskAttachment> {
  const problem = askAttachmentError(file);
  if (problem !== null) {
    throw new Error(problem);
  }
  const mediaType = askAttachmentMime(file);
  if (mediaType === null) {
    throw new Error("Choose a JPEG, PNG or WebP image, or a PDF.");
  }
  return {
    filename: file.name,
    media_type: mediaType,
    data_base64: await readFileAsBase64(file),
  };
}
