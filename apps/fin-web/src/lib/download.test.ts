import { afterEach, describe, expect, it, vi } from "vitest";

import { DOWNLOAD_REVOKE_DELAY_MS, downloadJsonFile } from "./download";

describe("downloadJsonFile", () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it("starts a JSON download and revokes the object URL only after a delay", async () => {
    vi.useFakeTimers();
    const createObjectURL = vi.fn((_blob: Blob) => "blob:fin-download");
    const revokeObjectURL = vi.fn();
    Object.defineProperty(URL, "createObjectURL", {
      configurable: true,
      writable: true,
      value: createObjectURL,
    });
    Object.defineProperty(URL, "revokeObjectURL", {
      configurable: true,
      writable: true,
      value: revokeObjectURL,
    });
    const anchors: HTMLAnchorElement[] = [];
    const click = vi
      .spyOn(HTMLAnchorElement.prototype, "click")
      .mockImplementation(function (this: HTMLAnchorElement) {
        anchors.push(this);
      });

    downloadJsonFile("fin-export.json", { hello: "world" });

    expect(createObjectURL).toHaveBeenCalledTimes(1);
    const blob = createObjectURL.mock.calls[0]?.[0] as Blob;
    expect(blob.type).toBe("application/json");
    expect(JSON.parse(await blob.text())).toEqual({ hello: "world" });
    expect(anchors).toHaveLength(1);
    expect(anchors[0]?.download).toBe("fin-export.json");
    expect(anchors[0]?.href).toBe("blob:fin-download");
    expect(click).toHaveBeenCalledTimes(1);
    expect(revokeObjectURL).not.toHaveBeenCalled();

    vi.advanceTimersByTime(DOWNLOAD_REVOKE_DELAY_MS - 1);
    expect(revokeObjectURL).not.toHaveBeenCalled();

    vi.advanceTimersByTime(1);
    expect(revokeObjectURL).toHaveBeenCalledWith("blob:fin-download");

    click.mockRestore();
  });
});
