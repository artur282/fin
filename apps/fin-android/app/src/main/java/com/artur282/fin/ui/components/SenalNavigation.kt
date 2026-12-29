package com.artur282.fin.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artur282.fin.ui.FinTab
import com.artur282.fin.ui.barLabel
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Signal
import java.util.Locale

// Señal navigation primitives.

private fun String.upper(): String = uppercase(Locale.ROOT)

/**
 * Navigation labels stay on one line for every font scale. The system font
 * scale is capped at 1.3x inside the bar and rail so the five tabs keep
 * readable labels instead of wrapping or colliding; TalkBack still reads the
 * full label.
 */
private const val MAX_NAV_FONT_SCALE = 1.3f

@Composable
private fun navDensity(): Density {
    val density = LocalDensity.current
    return Density(density.density, density.fontScale.coerceAtMost(MAX_NAV_FONT_SCALE))
}

@Composable
fun SenalPageHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    onRefresh: (() -> Unit)? = null,
    refreshing: Boolean = false,
    onBack: (() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth()) {
        if (onBack != null) {
            SenalMicroButton(text = "Back", onClick = onBack)
            Spacer(Modifier.height(10.dp))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title.upper(),
                style = MaterialTheme.typography.displayLarge,
                color = Ink,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            if (onRefresh != null) {
                SenalMicroButton(
                    text = if (refreshing) "Loading" else "Refresh",
                    onClick = onRefresh,
                    enabled = !refreshing,
                )
            }
        }
        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle.upper(),
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
            )
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(2.dp).background(Ink))
    }
}

@Composable
fun SenalBottomBar(
    selected: FinTab,
    onSelect: (FinTab) -> Unit,
) {
    CompositionLocalProvider(LocalDensity provides navDensity()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Ink)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .heightIn(min = 60.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FinTab.entries.forEach { tab ->
                val isSelected = tab == selected
                val labelColor by animateColorAsState(
                    targetValue = if (isSelected) Paper else Gray,
                    animationSpec = tween(180),
                    label = "tabLabelColor",
                )
                val indicator by animateFloatAsState(
                    targetValue = if (isSelected) 1f else 0f,
                    animationSpec = tween(200),
                    label = "tabIndicator",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 60.dp)
                        .selectable(
                            selected = isSelected,
                            role = Role.Tab,
                            onClick = { onSelect(tab) },
                        ),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = barLabel(tab).upper(),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.6.sp),
                        color = labelColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        Modifier
                            .width(18.dp)
                            .height(2.dp)
                            .graphicsLayer {
                                scaleX = indicator
                                alpha = indicator
                            }
                            .background(Signal),
                    )
                }
            }
        }
    }
}

/**
 * Wide-layout navigation: a square Señal rail on the left with visible labels.
 * Navigation bar insets are consumed here so the items clear the system bar.
 */
@Composable
fun SenalNavigationRail(
    selected: FinTab,
    onSelect: (FinTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxHeight()
            .background(Paper),
    ) {
        CompositionLocalProvider(LocalDensity provides navDensity()) {
            Column(
                modifier = Modifier
                    .width(96.dp)
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FinTab.entries.forEach { tab ->
                    val isSelected = tab == selected
                    val itemBackground by animateColorAsState(
                        targetValue = if (isSelected) Ink else Paper,
                        animationSpec = tween(180),
                        label = "railItemBackground",
                    )
                    val labelColor by animateColorAsState(
                        targetValue = if (isSelected) Paper else Ink,
                        animationSpec = tween(180),
                        label = "railLabelColor",
                    )
                    val indicator by animateFloatAsState(
                        targetValue = if (isSelected) 1f else 0f,
                        animationSpec = tween(200),
                        label = "railIndicator",
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .selectable(
                                selected = isSelected,
                                role = Role.Tab,
                                onClick = { onSelect(tab) },
                            )
                            .background(itemBackground),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = barLabel(tab).upper(),
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.6.sp),
                            color = labelColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(4.dp))
                        Box(
                            Modifier
                                .width(18.dp)
                                .height(2.dp)
                                .graphicsLayer {
                                    scaleX = indicator
                                    alpha = indicator
                                }
                                .background(Signal),
                        )
                    }
                }
            }
        }
        Box(
            Modifier
                .width(2.dp)
                .fillMaxHeight()
                .background(Ink),
        )
    }
}
