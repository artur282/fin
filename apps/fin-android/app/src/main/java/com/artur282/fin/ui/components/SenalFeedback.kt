package com.artur282.fin.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Signal
import java.util.Locale

// Señal feedback primitives: error cards, loading indicators and empty states.

private fun String.upper(): String = uppercase(Locale.ROOT)

@Composable
fun SenalErrorCard(
    message: String,
    modifier: Modifier = Modifier,
    requestId: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    SenalAppear {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .semantics {
                    liveRegion = LiveRegionMode.Assertive
                    stateDescription = message
                },
            shape = RectangleShape,
            color = Paper,
            contentColor = Signal,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(2.dp, Signal),
        ) {
            Column(Modifier.padding(16.dp)) {
                SenalLabel("Error", color = Signal)
                Spacer(Modifier.height(6.dp))
                Text(text = message, style = MaterialTheme.typography.bodyMedium, color = Signal)
                if (!requestId.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "REF $requestId",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
                if (onRetry != null) {
                    Spacer(Modifier.height(12.dp))
                    SenalButton(
                        text = "Retry",
                        onClick = onRetry,
                        variant = SenalButtonVariant.Secondary,
                    )
                }
            }
        }
    }
}

@Composable
fun SenalLoading(text: String = "Loading", modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                stateDescription = text
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            color = Ink,
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.width(10.dp))
        SenalLabel(text)
    }
}

@Composable
fun SenalEmptyState(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.upper(),
        style = MaterialTheme.typography.labelSmall,
        color = Muted,
        textAlign = TextAlign.Start,
        modifier = modifier.fillMaxWidth().padding(vertical = 10.dp),
    )
}

/** Single inline error treatment used inside forms, dialogs and feature screens. */
@Composable
fun SenalInlineError(message: String, modifier: Modifier = Modifier) {
    SenalAppear {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = Signal,
            modifier = modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/**
 * Flat Señal skeleton placeholder for first-load content. Each bar is a light
 * gray plate swept by a hard-edged ink band (no gradient), so motion stays
 * square and flat. The bars are decorative; one polite live-region state
 * description announces the wait.
 */
@Composable
fun SenalSkeleton(
    text: String = "Loading",
    modifier: Modifier = Modifier,
    lines: Int = 3,
) {
    val count = lines.coerceAtLeast(1)
    val transition = rememberInfiniteTransition(label = "skeleton")
    val sweep by transition.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
        ),
        label = "skeletonSweep",
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                stateDescription = text
            },
    ) {
        repeat(count) { index ->
            val fraction = when (index) {
                0 -> 0.65f
                1 -> 0.9f
                else -> 0.75f
            }
            Canvas(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(12.dp),
            ) {
                drawRect(color = LightGray)
                val band = size.width * 0.35f
                val left = sweep * size.width
                val start = left.coerceAtLeast(0f)
                val end = (left + band).coerceAtMost(size.width)
                if (end > start) {
                    drawRect(
                        color = Ink.copy(alpha = 0.10f),
                        topLeft = Offset(start, 0f),
                        size = Size(end - start, size.height),
                    )
                }
            }
            if (index < count - 1) Spacer(Modifier.height(8.dp))
        }
    }
}
