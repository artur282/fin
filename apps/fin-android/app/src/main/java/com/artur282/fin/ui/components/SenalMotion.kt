package com.artur282.fin.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * Enter-only Señal motion for feedback cards and dialogs: one short fade (plus
 * a vertical expand for inline cards) the first time the content is composed.
 * Uses standard Compose animation APIs, so the system animator duration scale
 * (remove animations) still applies.
 */
@Composable
internal fun SenalAppear(expand: Boolean = true, content: @Composable () -> Unit) {
    val visibleState = remember {
        MutableTransitionState(false).apply { targetState = true }
    }
    AnimatedVisibility(
        visibleState = visibleState,
        enter = if (expand) {
            fadeIn(animationSpec = tween(180)) + expandVertically(animationSpec = tween(220))
        } else {
            fadeIn(animationSpec = tween(150))
        },
        exit = fadeOut(animationSpec = tween(90)),
    ) {
        content()
    }
}
