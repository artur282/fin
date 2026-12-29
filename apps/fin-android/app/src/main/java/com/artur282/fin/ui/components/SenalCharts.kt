package com.artur282.fin.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.i18n.translateUiText
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.LightGray
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.Signal
import kotlin.math.abs
import kotlin.math.ceil

// Señal charts: flat Canvas rendering with square corners, no gradients or
// shadows. Geometry is pure Kotlin so it is covered by JVM unit tests.

/** One labelled signed value in a bar chart. */
data class SenalBarSpec(val label: String, val value: Long)

/** Pixel geometry for one bar inside the chart area. */
data class SenalBarGeometry(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val negative: Boolean,
)

/** Pixel geometry for a signed bar chart, including its zero baseline. */
data class SenalChartGeometry(
    val bars: List<SenalBarGeometry>,
    val baselineY: Float,
    val width: Float,
    val height: Float,
)

/**
 * Scales signed [values] into a [width] x [height] chart area with a zero
 * baseline. Positive and negative bars share one linear scale spanning the
 * returned [SenalChartGeometry.baselineY]. Empty input, non-positive sizes and
 * all-zero values return zero-height bars instead of dividing by zero.
 */
fun senalSignedBarGeometry(
    values: List<SenalBarSpec>,
    width: Float,
    height: Float,
    gap: Float = 8f,
): SenalChartGeometry {
    val safeWidth = if (width.isFinite() && width > 0f) width else 0f
    val safeHeight = if (height.isFinite() && height > 0f) height else 0f
    if (values.isEmpty() || safeWidth <= 0f || safeHeight <= 0f) {
        return SenalChartGeometry(
            bars = emptyList(),
            baselineY = safeHeight,
            width = safeWidth,
            height = safeHeight,
        )
    }

    val maxValue = values.maxOf { it.value }.toDouble().coerceAtLeast(0.0)
    val minValue = values.minOf { it.value }.toDouble().coerceAtMost(0.0)
    val span = maxValue - minValue

    val slot = safeWidth / values.size
    val safeGap = if (gap.isFinite()) gap.coerceIn(0f, slot * 0.5f) else 0f
    val barWidth = (slot - safeGap).coerceAtLeast(0f)

    if (span <= 0.0) {
        val flatBars = values.mapIndexed { index, _ ->
            SenalBarGeometry(
                left = index * slot + safeGap / 2f,
                top = safeHeight,
                width = barWidth,
                height = 0f,
                negative = false,
            )
        }
        return SenalChartGeometry(
            bars = flatBars,
            baselineY = safeHeight,
            width = safeWidth,
            height = safeHeight,
        )
    }

    val baselineY = ((maxValue / span) * safeHeight).toFloat().coerceIn(0f, safeHeight)
    val bars = values.mapIndexed { index, spec ->
        val negative = spec.value < 0L
        val rawHeight = (abs(spec.value.toDouble()) / span * safeHeight)
            .toFloat()
            .coerceIn(0f, safeHeight)
        val rawTop = if (negative) baselineY else baselineY - rawHeight
        val top = rawTop.coerceIn(0f, safeHeight)
        val barHeight = rawHeight.coerceIn(0f, (safeHeight - top).coerceAtLeast(0f))
        SenalBarGeometry(
            left = index * slot + safeGap / 2f,
            top = top,
            width = barWidth,
            height = barHeight,
            negative = negative,
        )
    }
    return SenalChartGeometry(
        bars = bars,
        baselineY = baselineY,
        width = safeWidth,
        height = safeHeight,
    )
}

/**
 * Fraction of [maxValue] represented by [value], clamped to 0..1 for
 * horizontal category meters. Non-positive inputs yield 0.
 */
fun senalMeterFraction(value: Long, maxValue: Long): Float {
    val magnitude = abs(value.toDouble())
    val maxMagnitude = abs(maxValue.toDouble())
    if (maxMagnitude <= 0.0) return 0f
    return (magnitude / maxMagnitude).toFloat().coerceIn(0f, 1f)
}

/**
 * Share of the positive side of a two-sided split (income vs expenses, in
 * minor units), clamped to 0..1. Both sides zero or negative total yield 0.
 */
fun senalSplitFraction(positive: Long, negative: Long): Float {
    val positiveMagnitude = abs(positive.toDouble())
    val negativeMagnitude = abs(negative.toDouble())
    val total = positiveMagnitude + negativeMagnitude
    if (!total.isFinite() || total <= 0.0) return 0f
    return (positiveMagnitude / total).toFloat().coerceIn(0f, 1f)
}

/** Accessible text alternative for a signed bar chart, built from formatted values. */
fun senalChartSummary(values: List<SenalBarSpec>, currency: String): String =
    values.joinToString(", ") { spec ->
        spec.label + " " + Money.signed(spec.value, currency)
    }

/**
 * Horizontal signed bars over a narrow canvas with labels underneath. The
 * whole chart exposes one merged content description for TalkBack, because
 * Canvas itself has no semantics.
 */
@Composable
fun SenalSignedBarChart(
    values: List<SenalBarSpec>,
    currency: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    chartHeight: Dp = 148.dp,
) {
    val localizedValues = values.map { it.copy(label = translateUiText(it.label)) }
    val summary = senalChartSummary(localizedValues, currency)
    val localizedTitle = title?.let { translateUiText(it) }
    val description = if (localizedTitle.isNullOrBlank()) summary else localizedTitle + ". " + summary
    val density = LocalDensity.current
    val baselinePx = with(density) { 2.dp.toPx() }
    val gapPx = with(density) { 12.dp.toPx() }
    val labelStep = if (values.size <= 7) 1 else ceil(values.size / 6.0).toInt()
    val progress = remember { Animatable(0f) }
    LaunchedEffect(values) {
        progress.snapTo(0f)
        progress.animateTo(1f, animationSpec = tween(durationMillis = 420))
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = description
            },
    ) {
        if (!title.isNullOrBlank()) {
            SenalLabel(title)
            Spacer(Modifier.height(8.dp))
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(chartHeight),
        ) {
            val geometry = senalSignedBarGeometry(
                values = values,
                width = size.width,
                height = size.height,
                gap = gapPx,
            )
            if (geometry.bars.isNotEmpty()) {
                val grown = progress.value
                geometry.bars.forEach { bar ->
                    if (bar.height > 0f && grown > 0f) {
                        val animatedHeight = bar.height * grown
                        val top = if (bar.negative) geometry.baselineY else geometry.baselineY - animatedHeight
                        drawRect(
                            color = if (bar.negative) Signal else Positive,
                            topLeft = Offset(bar.left, top),
                            size = Size(bar.width, animatedHeight),
                        )
                    }
                }
                if (size.width > 0f) {
                    val baselineTop = (geometry.baselineY - baselinePx / 2f)
                        .coerceIn(0f, (size.height - baselinePx).coerceAtLeast(0f))
                    drawRect(
                        color = Ink,
                        topLeft = Offset(0f, baselineTop),
                        size = Size(size.width, baselinePx),
                    )
                }
            }
        }
        if (values.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth()) {
                values.forEachIndexed { index, spec ->
                    val visible = index % labelStep == 0
                    Text(
                        text = if (visible) spec.label else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).padding(horizontal = 1.dp),
                    )
                }
            }
        }
    }
}

/** Flat horizontal meter for category shares: square corners, no gradient. */
@Composable
fun SenalBarMeter(
    fraction: Float,
    color: Color = Signal,
    modifier: Modifier = Modifier,
    track: Color = LightGray,
    meterHeight: Dp = 8.dp,
) {
    val clamped = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { started = true }
    val animatedFraction by animateFloatAsState(
        targetValue = if (started) clamped else 0f,
        animationSpec = tween(durationMillis = 420),
        label = "meterFraction",
    )
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(meterHeight),
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        drawRect(
            color = track,
            topLeft = Offset.Zero,
            size = size,
        )
        if (animatedFraction > 0f) {
            drawRect(
                color = color,
                topLeft = Offset.Zero,
                size = Size(size.width * animatedFraction, size.height),
            )
        }
    }
}

/**
 * Flat two-tone share bar (positive share over negative track), used for the
 * income/expense split on Home and Reports. The figures are always printed in
 * adjacent rows, so the bar itself is decorative and hidden from TalkBack.
 */
@Composable
fun SenalSplitBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    fill: Color = Positive,
    track: Color = Signal,
    meterHeight: Dp = 8.dp,
) {
    val clamped = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { started = true }
    val animatedFraction by animateFloatAsState(
        targetValue = if (started) clamped else 0f,
        animationSpec = tween(durationMillis = 460),
        label = "splitBarFraction",
    )
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(meterHeight)
            .clearAndSetSemantics {},
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        drawRect(
            color = track,
            topLeft = Offset.Zero,
            size = size,
        )
        if (animatedFraction > 0f) {
            drawRect(
                color = fill,
                topLeft = Offset.Zero,
                size = Size(size.width * animatedFraction, size.height),
            )
        }
    }
}
