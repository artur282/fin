/** Delay before releasing a downloaded object URL so the browser can start saving the file. */
export const DOWNLOAD_REVOKE_DELAY_MS = 1000;

/**
 * Trigger a JSON file download in the browser.
 *
 * Some browsers cancel the download if the blob URL is revoked in the same
 * task as the click, so revocation is deferred. This only starts the download:
 * the page cannot confirm that the browser actually saved the file.
 */
export function downloadJsonFile(fileName: string, payload: unknown): void {
  const blob = new Blob([JSON.stringify(payload, null, 2)], {
    type: "application/json",
  });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = fileName;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), DOWNLOAD_REVOKE_DELAY_MS);
}
