package com.aria.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.aria.app.ui.theme.TerminalCursor
import com.aria.app.ui.theme.TerminalError
import com.aria.app.ui.theme.TerminalInfo
import com.aria.app.ui.theme.TerminalSuccess
import com.aria.app.ui.theme.TerminalTextMuted
import com.aria.app.ui.theme.TerminalWarning
import kotlinx.coroutines.delay

/**
 * Pulsing terminal cursor block
 */
@Composable
fun TerminalCursorBlock(
    modifier: Modifier = Modifier,
    color: Color = TerminalCursor
) {
    val infiniteTransition = rememberInfiniteTransition(label = "cursor")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(530, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "cursorAlpha"
    )

    Box(
        modifier = modifier
            .width(8.dp)
            .height(16.dp)
            .alpha(alpha)
            .background(color)
    )
}

/**
 * Pulsing terminal cursor character (pipe)
 */
@Composable
fun TerminalCursorChar(
    modifier: Modifier = Modifier,
    color: Color = TerminalCursor
) {
    val infiniteTransition = rememberInfiniteTransition(label = "cursor")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(530, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "cursorAlpha"
    )

    Text(
        text = "|",
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        modifier = modifier.alpha(alpha)
    )
}

/**
 * Braille spinner (terminal loading indicator)
 */
@Composable
fun BrailleSpinner(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface
) {
    val frames = listOf("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏")
    var frameIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(80)
            frameIndex = (frameIndex + 1) % frames.size
        }
    }

    Text(
        text = frames[frameIndex],
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        modifier = modifier
    )
}

/**
 * Dot spinner alternative
 */
@Composable
fun DotSpinner(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface
) {
    val frames = listOf("⠁", "⠂", "⠄", "⡀", "⢀", "⠠", "⠐", "⠈")
    var frameIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(100)
            frameIndex = (frameIndex + 1) % frames.size
        }
    }

    Text(
        text = frames[frameIndex],
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        modifier = modifier
    )
}

/**
 * Line spinner using box drawing characters
 */
@Composable
fun LineSpinner(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface
) {
    val frames = listOf("─", "\\", "│", "/")
    var frameIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(100)
            frameIndex = (frameIndex + 1) % frames.size
        }
    }

    Text(
        text = frames[frameIndex],
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        modifier = modifier
    )
}

/**
 * Terminal-style card with hairline border
 */
@Composable
fun TerminalCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline,
                shape = MaterialTheme.shapes.small
            )
            .background(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.small
            )
            .padding(12.dp),
        content = content
    )
}

/**
 * Terminal prompt prefix
 */
@Composable
fun TerminalPrompt(
    text: String = ">",
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
    )
}

/**
 * Status indicator with terminal styling
 */
@Composable
fun TerminalStatusIndicator(
    status: TerminalStatus,
    label: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = status.symbol,
            style = MaterialTheme.typography.bodyMedium,
            color = status.color
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

enum class TerminalStatus(val symbol: String, val color: Color) {
    SUCCESS("●", TerminalSuccess),
    WARNING("●", TerminalWarning),
    ERROR("●", TerminalError),
    INFO("●", TerminalInfo),
    PENDING("○", TerminalTextMuted)
}

/**
 * Terminal-style progress bar using block characters
 */
@Composable
fun TerminalProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    width: Int = 20
) {
    val filled = (progress * width).toInt().coerceIn(0, width)
    val empty = width - filled
    val progressText = "[" + "█".repeat(filled) + "░".repeat(empty) + "]"

    Text(
        text = progressText,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
    )
}

/**
 * Terminal-style section header with line
 */
@Composable
fun TerminalSectionHeader(
    title: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "─── $title ",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outline)
        )
    }
}
