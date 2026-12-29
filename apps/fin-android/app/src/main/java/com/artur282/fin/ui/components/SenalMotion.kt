package com.artur282.fin.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.i18n.translateUiText
import com.artur282.fin.ui.theme.Signal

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

/**
 * Waiting indicator for a pending AI answer: four square signal bars rising
 * and falling in a wave next to a label. Replaces the spinner on the Ask
 * screen so the wait reads in Señal geometry. The row is a polite live region
 * announcing [text]; the bars themselves are decorative.
 */
@Composable
fun SenalTypingIndicator(text: String = "Thinking", modifier: Modifier = Modifier) {
    val description = translateUiText(text)
    val transition = rememberInfiniteTransition(label = "typingBars")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                stateDescription = description
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .height(18.dp)
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            repeat(4) { index ->
                val scale by transition.animateFloat(
                    initialValue = 0.3f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(
                            durationMillis = 380,
                            delayMillis = index * 110,
                            easing = LinearEasing,
                        ),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "typingBar$index",
                )
                Box(
                    Modifier
                        .width(4.dp)
                        .fillMaxHeight(scale)
                        .background(Signal),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        SenalLabel(text)
    }
}
