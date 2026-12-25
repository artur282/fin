import { afterEach, describe, expect, it } from "vitest";

import {
  ONBOARDING_COPY,
  defaultModelFor,
  languageLabel,
  localOnboardingState,
  needsOnboarding,
  normalizeLanguage,
  preferredLanguageFor,
  saveLocalOnboarding,
} from "./onboarding";

describe("onboarding helpers", () => {
  afterEach(() => {
    localStorage.clear();
  });

  it("normalizes languages and labels them", () => {
    expect(normalizeLanguage("es")).toBe("es");
    expect(normalizeLanguage("en")).toBe("en");
    expect(normalizeLanguage("fr")).toBe("en");
    expect(normalizeLanguage(undefined)).toBe("en");
    expect(languageLabel("es")).toBe("Español");
    expect(languageLabel("en")).toBe("English");
  });

  it("stores device-local onboarding completion and language per profile", () => {
    expect(localOnboardingState("profile-a")).toEqual({ completed: false, language: "en" });
    saveLocalOnboarding("profile-a", { language: "es" });
    expect(localOnboardingState("profile-a")).toEqual({ completed: false, language: "es" });
    saveLocalOnboarding("profile-a", { completed: true });
    expect(localOnboardingState("profile-a")).toEqual({ completed: true, language: "es" });
    expect(localOnboardingState("profile-b")).toEqual({ completed: false, language: "en" });
  });

  it("falls back safely when stored JSON is corrupt", () => {
    localStorage.setItem("fin:onboarding:profile-a", "{not json");
    expect(localOnboardingState("profile-a")).toEqual({ completed: false, language: "en" });
  });

  it("decides onboarding need for server and local profiles", () => {
    const incomplete = { id: "user-1", onboarding_completed: false };
    const completed = { id: "user-1", onboarding_completed: true };
    const legacy = { id: "user-1" };

    expect(needsOnboarding(null, "server")).toBe(false);
    expect(needsOnboarding(incomplete, "server")).toBe(true);
    expect(needsOnboarding(completed, "server")).toBe(false);
    expect(needsOnboarding(legacy, "browser")).toBe(false);

    expect(needsOnboarding({ id: "profile-a" }, "local")).toBe(true);
    saveLocalOnboarding("profile-a", { completed: true });
    expect(needsOnboarding({ id: "profile-a" }, "local")).toBe(false);
  });

  it("prefers device-local language for local profiles", () => {
    saveLocalOnboarding("profile-a", { language: "es" });
    expect(preferredLanguageFor({ id: "profile-a", preferred_language: "en" }, "local")).toBe(
      "es",
    );
    expect(preferredLanguageFor({ id: "user-1", preferred_language: "es" }, "server")).toBe("es");
    expect(preferredLanguageFor(null, "server")).toBe("en");
  });

  it("exposes catalog default models with OpenCode first-class", () => {
    expect(defaultModelFor("opencode")).toBe("deepseek-v4.1-flash");
    expect(defaultModelFor("openai")).toBe("gpt-4.1-mini");
    expect(defaultModelFor("mock")).toBe("mock");
  });

  it("has English and Spanish copy for every step", () => {
    for (const copy of Object.values(ONBOARDING_COPY)) {
      expect(copy.steps.welcome.title).toBeTruthy();
      expect(copy.steps.currency.title).toBeTruthy();
      expect(copy.steps.ai.title).toBeTruthy();
      expect(copy.steps.account.title).toBeTruthy();
      expect(copy.steps.done.title).toBeTruthy();
    }
    expect(ONBOARDING_COPY.es.steps.welcome.title).not.toBe(
      ONBOARDING_COPY.en.steps.welcome.title,
    );
  });
});
