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

export const CAMERA_MAX_EDGE = 1600;
export const CAMERA_JPEG_QUALITY = 0.85;

/** True when the browser exposes a live camera stream for in-app capture. */
export function cameraSupported(): boolean {
  return (
    typeof navigator !== "undefined" &&
    typeof navigator.mediaDevices?.getUserMedia === "function"
  );
}

export function cameraPhotoFilename(now: Date = new Date()): string {
  const pad = (value: number) => String(value).padStart(2, "0");
  const date = `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}`;
  const time = `${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}`;
  return `photo-${date}-${time}.jpg`;
}

export function cameraCaptureSize(
  width: number,
  height: number,
): { width: number; height: number } {
  if (width <= 0 || height <= 0) {
    return { width: 0, height: 0 };
  }
  const scale = Math.min(1, CAMERA_MAX_EDGE / Math.max(width, height));
  return {
    width: Math.max(1, Math.round(width * scale)),
    height: Math.max(1, Math.round(height * scale)),
  };
}

export function cameraErrorMessage(error: unknown): string {
  const name =
    error instanceof Error || error instanceof DOMException ? error.name : "";
  if (name === "NotAllowedError" || name === "SecurityError") {
    return "Camera permission was denied.";
  }
  if (name === "NotFoundError" || name === "OverconstrainedError") {
    return "No camera was found on this device.";
  }
  return "Could not open the camera.";
}

/** Capture the current video frame as a bounded JPEG attachment. */
export async function captureCameraFrame(
  video: HTMLVideoElement,
  now: Date = new Date(),
): Promise<SelectedAskAttachment> {
  const size = cameraCaptureSize(video.videoWidth, video.videoHeight);
  if (size.width === 0 || size.height === 0) {
    throw new Error("Could not capture the photo.");
  }
  const canvas = document.createElement("canvas");
  canvas.width = size.width;
  canvas.height = size.height;
  const context = canvas.getContext("2d");
  if (context === null) {
    throw new Error("Could not capture the photo.");
  }
  context.drawImage(video, 0, 0, size.width, size.height);
  const blob = await new Promise<Blob | null>((resolve) => {
    canvas.toBlob(resolve, "image/jpeg", CAMERA_JPEG_QUALITY);
  });
  if (blob === null) {
    throw new Error("Could not capture the photo.");
  }
  const file = new File([blob], cameraPhotoFilename(now), { type: "image/jpeg" });
  return readAskAttachment(file);
}
