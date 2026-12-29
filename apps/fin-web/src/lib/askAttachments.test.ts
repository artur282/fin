import { afterEach, describe, expect, it, vi } from "vitest";

import {
  CAMERA_MAX_EDGE,
  cameraCaptureSize,
  cameraErrorMessage,
  cameraPhotoFilename,
  cameraSupported,
  captureCameraFrame,
} from "./askAttachments";

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe("ask attachments camera helpers", () => {
  it("builds a timestamped JPEG filename", () => {
    const when = new Date(2026, 11, 29, 8, 5, 9);
    expect(cameraPhotoFilename(when)).toBe("photo-20261229-080509.jpg");
  });

  it("scales captures to the maximum edge while keeping aspect ratio", () => {
    expect(cameraCaptureSize(3200, 2400)).toEqual({
      width: CAMERA_MAX_EDGE,
      height: 1200,
    });
    expect(cameraCaptureSize(800, 600)).toEqual({ width: 800, height: 600 });
    expect(cameraCaptureSize(0, 600)).toEqual({ width: 0, height: 0 });
  });

  it("maps camera errors to friendly messages", () => {
    expect(cameraErrorMessage(new DOMException("no", "NotAllowedError"))).toBe(
      "Camera permission was denied.",
    );
    expect(cameraErrorMessage(new DOMException("none", "NotFoundError"))).toBe(
      "No camera was found on this device.",
    );
    expect(cameraErrorMessage(new Error("boom"))).toBe("Could not open the camera.");
  });

  it("reports whether live camera capture is available", () => {
    const original = navigator.mediaDevices;
    vi.stubGlobal("navigator", { mediaDevices: undefined });
    expect(cameraSupported()).toBe(false);
    vi.stubGlobal("navigator", {
      mediaDevices: { getUserMedia: vi.fn() },
    });
    expect(cameraSupported()).toBe(true);
    vi.stubGlobal("navigator", { mediaDevices: original });
  });

  it("captures a video frame as a JPEG attachment", async () => {
    const drawImage = vi.fn();
    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue({
      drawImage,
    } as unknown as CanvasRenderingContext2D);
    vi.spyOn(HTMLCanvasElement.prototype, "toBlob").mockImplementation((callback) => {
      callback(new Blob(["photo-bytes"], { type: "image/jpeg" }));
    });
    const video = {
      videoWidth: 3200,
      videoHeight: 2400,
    } as unknown as HTMLVideoElement;

    const attachment = await captureCameraFrame(
      video,
      new Date(2026, 11, 29, 8, 5, 9),
    );

    expect(drawImage).toHaveBeenCalledWith(video, 0, 0, 1600, 1200);
    expect(attachment).toEqual({
      filename: "photo-20261229-080509.jpg",
      media_type: "image/jpeg",
      data_base64: btoa("photo-bytes"),
    });
  });

  it("rejects frames without dimensions", async () => {
    const video = { videoWidth: 0, videoHeight: 0 } as unknown as HTMLVideoElement;
    await expect(captureCameraFrame(video)).rejects.toThrow("Could not capture the photo.");
  });
});
