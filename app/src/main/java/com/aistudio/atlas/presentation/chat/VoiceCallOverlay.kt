package com.aistudio.atlas.presentation.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import android.graphics.BitmapFactory
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aistudio.atlas.presentation.VoiceCallState
import com.aistudio.atlas.presentation.VoiceUiState

@Composable
fun VoiceCallOverlay(
    state: VoiceUiState,
    onInterrupt: () -> Unit,
    onRetry: () -> Unit = {},
    onToggleScreenMode: () -> Unit = {},
    onOpenOtherApp: () -> Unit = {},
    onEnd: () -> Unit
) {
    val isThai = LocalConfiguration.current.locales[0].language == "th"
    val pulseTransition = rememberInfiniteTransition(label = "voicePulse")
    val pulse by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(animation = tween(900), repeatMode = RepeatMode.Reverse),
        label = "micPulse"
    )
    val orbColor = when (state.state) {
        VoiceCallState.Listening -> MaterialTheme.colorScheme.primaryContainer
        VoiceCallState.Speaking -> MaterialTheme.colorScheme.tertiaryContainer
        VoiceCallState.Thinking -> MaterialTheme.colorScheme.surfaceContainerHigh
        VoiceCallState.Error -> MaterialTheme.colorScheme.errorContainer
        VoiceCallState.Idle -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val orbContentColor = when (state.state) {
        VoiceCallState.Listening -> MaterialTheme.colorScheme.onPrimaryContainer
        VoiceCallState.Speaking -> MaterialTheme.colorScheme.onTertiaryContainer
        VoiceCallState.Error -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val statusText = when (state.state) {
        VoiceCallState.Listening -> if (isThai) "\u0e01\u0e33\u0e25\u0e31\u0e07\u0e1f\u0e31\u0e07\u2026" else "Listening\u2026"
        VoiceCallState.Thinking -> if (isThai) "\u0e01\u0e33\u0e25\u0e31\u0e07\u0e04\u0e34\u0e14\u2026" else "Thinking\u2026"
        VoiceCallState.Speaking -> if (isThai) "\u0e01\u0e33\u0e25\u0e31\u0e07\u0e1e\u0e39\u0e14\u2026" else "Speaking\u2026"
        VoiceCallState.Error -> if (isThai) "\u0e40\u0e01\u0e34\u0e14\u0e02\u0e49\u0e2d\u0e1c\u0e34\u0e14" else "Error"
        VoiceCallState.Idle -> ""
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(40.dp))
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier.size(190.dp)
                        .clickable(enabled = state.state == VoiceCallState.Speaking) { onInterrupt() }
                        .graphicsLayer {
                            val scale = when (state.state) {
                                VoiceCallState.Listening -> 1f + state.audioLevel * 0.28f
                                VoiceCallState.Speaking -> pulse
                                else -> 1f
                            }
                            scaleX = scale
                            scaleY = scale
                        }
                        .background(orbColor, CircleShape)
                )
                Icon(Icons.Filled.Mic, contentDescription = null, tint = orbContentColor, modifier = Modifier.size(72.dp))
            }
            Spacer(Modifier.height(24.dp))
            Text(statusText, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            if (state.ttsNotice.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = state.ttsNotice,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center
                )
            }
            if (state.userPartial.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = state.userPartial,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            if (state.errorMessage.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = state.errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            }
            val screenshotPath = state.screenshotPath
            if (screenshotPath != null) {
                Spacer(Modifier.height(16.dp))
                val bitmap = remember(screenshotPath, state.screenshotTick) {
                    runCatching { BitmapFactory.decodeFile(screenshotPath) }.getOrNull()
                }
                if (bitmap != null) {
                    Text(
                        text = "หน้าจอล่าสุดที่ Atlas เห็น",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "ล่าสุดที่ Atlas เห็น",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(170.dp)
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            val captionScroll = rememberScrollState()
            LaunchedEffect(state.assistantText.length) {
                captionScroll.scrollTo(captionScroll.maxValue)
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(captionScroll)) {
                if (state.assistantText.isNotBlank()) {
                    MarkdownText(text = state.assistantText)
                }
            }
            Row {
                OutlinedButton(onClick = onToggleScreenMode) {
                    Text(if (state.screenMode) "สั่งหน้าจอ: เปิด" else "สั่งหน้าจอ: ปิด")
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onOpenOtherApp) {
                    Text("ไปแอปอื่น")
                }
            }
            Spacer(Modifier.height(12.dp))
            if (state.state == VoiceCallState.Error) {
                OutlinedButton(onClick = onRetry) {
                    Text(if (isThai) "\u0e25\u0e2d\u0e07\u0e2d\u0e35\u0e01\u0e04\u0e23\u0e31\u0e49\u0e07" else "Try again")
                }
                Spacer(Modifier.height(12.dp))
            }
            if (state.state == VoiceCallState.Speaking) {
                OutlinedButton(onClick = onInterrupt) {
                    Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (isThai) "\u0e2b\u0e22\u0e38\u0e14\u0e1e\u0e39\u0e14" else "Stop speaking")
                }
                Spacer(Modifier.height(12.dp))
            }
            Row {
                Button(
                    onClick = onEnd,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                ) {
                    Icon(Icons.Filled.CallEnd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (isThai) "\u0e27\u0e32\u0e07\u0e2a\u0e32\u0e22" else "End call")
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}