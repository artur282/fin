package com.artur282.fin.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Test

class OnboardingAccessibilityTest {

    @Test
    fun progressMapsEveryStepToItsNumber() {
        assertEquals(1, onboardingProgress(OnboardingStep.WELCOME).stepNumber)
        assertEquals(2, onboardingProgress(OnboardingStep.CURRENCY).stepNumber)
        assertEquals(3, onboardingProgress(OnboardingStep.AI).stepNumber)
        assertEquals(4, onboardingProgress(OnboardingStep.ACCOUNT).stepNumber)
        assertEquals(5, onboardingProgress(OnboardingStep.DONE).stepNumber)
        assertEquals(
            listOf(
                "Step 1 of 5 · Personal ledger",
                "Step 2 of 5 · Personal ledger",
                "Step 3 of 5 · Personal ledger",
                "Step 4 of 5 · Personal ledger",
                "Step 5 of 5 · Personal ledger",
            ),
            OnboardingStep.entries.map { onboardingProgress(it).label },
        )
    }

    @Test
    fun progressFractionTracksTheFiveStepTour() {
        val progress = onboardingProgress(OnboardingStep.CURRENCY)
        assertEquals(5, progress.total)
        assertEquals(0.4f, progress.fraction, 0.0001f)
        assertEquals(1f, onboardingProgress(OnboardingStep.DONE).fraction, 0.0001f)
    }

    @Test
    fun choiceFieldDescriptionIncludesLabelAndValue() {
        assertEquals(
            "Language: English",
            choiceFieldDescription("Language", "English"),
        )
        assertEquals(
            "Account type: Checking",
            choiceFieldDescription("Account type", "Checking"),
        )
    }
}
