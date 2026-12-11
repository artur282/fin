import { describe, expect, it } from "vitest";

import { formatTokenUsage, providerLabel, providerRequiresApiKey } from "./ai";

describe("ai helpers", () => {
  it("labels known providers and falls back to the raw value", () => {
    expect(providerLabel("openai")).toBe("OpenAI");
    expect(providerLabel("mock")).toBe("Mock (no key required)");
    expect(providerLabel("custom")).toBe("custom");
  });

  it("requires an API key for every provider except mock", () => {
    expect(providerRequiresApiKey("openai")).toBe(true);
    expect(providerRequiresApiKey("mock")).toBe(false);
  });

  it("formats token usage only when the provider reports tokens", () => {
    expect(
      formatTokenUsage({ input_tokens: 800, output_tokens: 434, total_tokens: 1234 }),
    ).toBe("1,234 tokens (800 in / 434 out)");
    expect(formatTokenUsage({ input_tokens: 0, output_tokens: 0, total_tokens: 0 })).toBe("");
  });
});
