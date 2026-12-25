/** Display helpers for the AI gateway. Values come from the API, never invented. */

import type { AIProviderName, AIUsage } from "./types";

export const AI_PROVIDERS: ReadonlyArray<{ value: AIProviderName; label: string }> = [
  { value: "mock", label: "Mock (no key required)" },
  { value: "openai", label: "OpenAI" },
  { value: "anthropic", label: "Anthropic" },
  { value: "gemini", label: "Google Gemini" },
  { value: "openrouter", label: "OpenRouter" },
  { value: "groq", label: "Groq" },
  { value: "deepseek", label: "DeepSeek" },
  { value: "mistral", label: "Mistral" },
  { value: "together", label: "Together AI" },
  { value: "opencode", label: "OpenCode" },
];

export function providerLabel(provider: string): string {
  return AI_PROVIDERS.find((option) => option.value === provider)?.label ?? provider;
}

/** The mock provider is deterministic and needs no secret; every other one does. */
export function providerRequiresApiKey(provider: string): boolean {
  return provider !== "mock";
}

export function formatTokenUsage(usage: AIUsage): string {
  if (usage.total_tokens <= 0) {
    return "";
  }
  const total = new Intl.NumberFormat("en-US").format(usage.total_tokens);
  return `${total} tokens (${usage.input_tokens} in / ${usage.output_tokens} out)`;
}
