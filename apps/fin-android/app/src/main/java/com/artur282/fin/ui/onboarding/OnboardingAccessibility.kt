package com.artur282.fin.ui.onboarding

const val ONBOARDING_STEP_COUNT = 5

/** Visible progress copy and fraction for the onboarding tour. */
data class OnboardingProgress(
    val stepNumber: Int,
    val total: Int = ONBOARDING_STEP_COUNT,
) {
    val label: String
        get() = "Step $stepNumber of $total · Personal ledger"

    val fraction: Float
        get() = stepNumber.toFloat() / total.toFloat()
}

fun onboardingProgress(step: OnboardingStep): OnboardingProgress = when (step) {
    OnboardingStep.WELCOME -> OnboardingProgress(1)
    OnboardingStep.CURRENCY -> OnboardingProgress(2)
    OnboardingStep.AI -> OnboardingProgress(3)
    OnboardingStep.ACCOUNT -> OnboardingProgress(4)
    OnboardingStep.DONE -> OnboardingProgress(5)
}

/** Spoken label for a custom choice field, combining its caption and value. */
fun choiceFieldDescription(label: String, value: String): String = "$label: $value"
