package com.aria.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aria.app.ui.theme.TerminalError
import com.aria.app.ui.theme.TerminalSuccess
import com.aria.app.ui.theme.TerminalTextMuted

@Composable
fun RecordingTab(
    isRecording: Boolean,
    recordingDurationSeconds: Int,
    hasPermission: Boolean,
    hasVault: Boolean,
    lastRecordingFilename: String?,
    recordingError: String?,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Duration display - terminal style with fixed-width
        Text(
            text = formatDuration(recordingDurationSeconds),
            style = MaterialTheme.typography.displayLarge,
            fontWeight = FontWeight.Normal,
            color = if (isRecording) {
                TerminalError
            } else {
                TerminalTextMuted
            }
        )

        Spacer(modifier = Modifier.height(48.dp))

        // Record button - terminal style (square)
        RecordButton(
            isRecording = isRecording,
            enabled = hasPermission && hasVault,
            onClick = {
                if (isRecording) {
                    onStopRecording()
                } else {
                    onStartRecording()
                }
            }
        )

        Spacer(modifier = Modifier.height(24.dp))

        // Status text
        val statusText = when {
            !hasVault -> "Select a vault in Settings first"
            !hasPermission -> "Grant microphone permission in Settings"
            isRecording -> "Tap to stop recording"
            else -> "Tap to start recording"
        }

        Text(
            text = statusText,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(32.dp))

        // Last recording filename or error
        if (recordingError != null) {
            Text(
                text = "Error: $recordingError",
                style = MaterialTheme.typography.bodyMedium,
                color = TerminalError,
                textAlign = TextAlign.Center
            )
        } else if (lastRecordingFilename != null) {
            Text(
                text = "Saved: $lastRecordingFilename",
                style = MaterialTheme.typography.bodyMedium,
                color = TerminalSuccess,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun RecordButton(
    isRecording: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    // Pulsing animation when recording
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val scale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isRecording) 1.05f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(600),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scale"
    )

    // Color animation - terminal style
    val buttonColor by animateColorAsState(
        targetValue = when {
            !enabled -> MaterialTheme.colorScheme.surfaceVariant
            isRecording -> TerminalError
            else -> TerminalError.copy(alpha = 0.7f)
        },
        animationSpec = tween(300),
        label = "buttonColor"
    )

    val borderColor by animateColorAsState(
        targetValue = when {
            !enabled -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
            isRecording -> TerminalError
            else -> MaterialTheme.colorScheme.outline
        },
        animationSpec = tween(300),
        label = "borderColor"
    )

    // Terminal-style square button with rounded corners
    Box(
        modifier = Modifier
            .size(100.dp)
            .scale(if (isRecording) scale else 1f)
            .clip(RoundedCornerShape(8.dp))
            .border(2.dp, borderColor, RoundedCornerShape(8.dp))
            .background(Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        // Inner shape
        Box(
            modifier = Modifier
                .size(if (isRecording) 32.dp else 64.dp)
                .clip(RoundedCornerShape(if (isRecording) 4.dp else 8.dp))
                .background(buttonColor)
        )
    }
}

private fun formatDuration(seconds: Int): String {
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hours > 0) {
        String.format("%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format("%02d:%02d", minutes, secs)
    }
}
