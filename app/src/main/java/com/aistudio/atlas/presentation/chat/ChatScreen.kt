package com.aistudio.atlas.presentation.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

import androidx.compose.foundation.layout.imePadding
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aistudio.atlas.R
import com.aistudio.atlas.domain.model.MessageRecord
import com.aistudio.atlas.presentation.AtlasViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(viewModel: AtlasViewModel, onOpenHistory: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val voicePermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.startVoiceCall(context) else viewModel.voicePermissionDenied()
    }
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val cursorTransition = rememberInfiniteTransition(label = "streamCursor")
    val cursorAlpha by cursorTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.15f,
        animationSpec = infiniteRepeatable(animation = tween(450), repeatMode = RepeatMode.Reverse),
        label = "cursorAlpha"
    )
    val showScrollFab by remember {
        derivedStateOf { listState.canScrollForward }
    }
    val isThai = LocalConfiguration.current.locales[0].language == "th"

    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(state.messages.lastIndex) }
        }
    }

    val totalItemCount = state.messages.size +
        (if (state.busy && state.reasoningText.isNotBlank()) 1 else 0) +
        (if (state.busy && state.streamingText.isNotBlank()) 1 else 0)
    LaunchedEffect(state.streamingText.length, state.reasoningText.length) {
        if (totalItemCount == 0) return@LaunchedEffect
        val info = listState.layoutInfo
        val lastVisibleIndex = info.visibleItemsInfo.lastOrNull()?.index ?: -1
        val nearBottom = info.totalItemsCount == 0 || lastVisibleIndex >= info.totalItemsCount - 3
        if (nearBottom) {
            val lastIndex = totalItemCount - 1
            val itemInfo = info.visibleItemsInfo.firstOrNull { it.index == lastIndex }
            val overflow = if (itemInfo != null) {
                (itemInfo.size - info.viewportSize.height + 32).coerceAtLeast(0)
            } else {
                0
            }
            runCatching { listState.scrollToItem(lastIndex, overflow) }
        }
    }

    Box(modifier = Modifier.fillMaxSize().imePadding()) {
    if (voiceState.inCall) {
        VoiceCallOverlay(
            state = voiceState,
            onInterrupt = { viewModel.interruptVoice() },
            onRetry = {
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (granted) viewModel.interruptVoice() else voicePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            },
            onToggleScreenMode = { viewModel.toggleScreenMode() },
            onOpenOtherApp = { viewModel.openOtherApp() },
            onEnd = { viewModel.endVoiceCall() }
        )
    } else {
    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            if (state.messages.isEmpty()) {
                item {
                    EmptyChatState(
                        onShellCheck = { viewModel.send("Use shell_status and tell me exactly what is ready or broken.") },
                        onNews = { viewModel.send("ค้นข่าวล่าสุดวันนี้ด้วย web_search แล้วสรุปสั้นๆ ขนาดๆพร้อมแหล่งที่มา") },
                        onFiles = { viewModel.send("ดูไฟล์ใน workspace ด้วย fs_list แล้วบอกว่ามีอะไรอู่บ้าง") },
                        onOpenHistory = onOpenHistory
                    )
                }
            }
            items(state.messages, key = { it.id }) { message ->
                Box(modifier = Modifier.animateItem()) {
                    MessageRow(message)
                }
            }
            if (state.busy && state.reasoningText.isNotBlank()) {
                item(key = "reasoning") {
                    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                        Text(
                            text = state.reasoningText.takeLast(600) + " \u258D",
                            style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (state.busy && state.streamingText.isNotBlank()) {
                item(key = "streaming") {
                    AssistantBubble(text = state.streamingText + " \u258D", trailingCursorAlpha = cursorAlpha)
                }
            }
        }

        if (state.error != null) {
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { viewModel.clearError() }) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cancel))
                    }
                }
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(28.dp),
            shadowElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                TextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f).testTag("chat_input"),
                    placeholder = { Text(stringResource(R.string.message_hint)) },
                    maxLines = 5,
                    shape = RoundedCornerShape(24.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent
                    )
                )
                Spacer(Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (granted) viewModel.startVoiceCall(context) else voicePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    enabled = !state.busy,
                    modifier = Modifier.testTag("chat_voice_call")
                ) {
                    Icon(Icons.Filled.Mic, contentDescription = if (isThai) "\u0e42\u0e17\u0e23\u0e04\u0e38\u0e22\u0e14\u0e49\u0e27\u0e22\u0e40\u0e2a\u0e35\u0e22\u0e07" else "Voice call")
                }
                FilledIconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (state.busy) {
                            viewModel.stop()
                        } else {
                            val text = draft
                            draft = ""
                            viewModel.send(text)
                        }
                    },
                    enabled = state.busy || draft.isNotBlank(),
                    modifier = Modifier.size(48.dp).testTag("chat_send")
                ) {
                    AnimatedContent(
                        targetState = state.busy,
                        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
                        label = "sendStop"
                    ) { busy ->
                        Icon(
                            imageVector = if (busy) Icons.Filled.Stop else Icons.Filled.ArrowUpward,
                            contentDescription = stringResource(if (busy) R.string.stop else R.string.send)
                        )
                    }
                }
            }
        }
    }
    }

        AnimatedVisibility(
            visible = showScrollFab && !voiceState.inCall && state.messages.isNotEmpty(),
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 84.dp)
        ) {
            SmallFloatingActionButton(
                onClick = {
                    scope.launch { listState.animateScrollToItem(totalItemCount - 1, 10_000_000) }
                },
                modifier = Modifier.testTag("chat_scroll_bottom")
            ) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = if (isThai) "\u0e40\u0e25\u0e37\u0e48\u0e2d\u0e19\u0e25\u0e07\u0e25\u0e48\u0e32\u0e22\u0e2a\u0e38\u0e14" else "Scroll to bottom")
            }
        }
    }
}

@Composable
private fun MessageRow(message: MessageRecord) {
    when (message.role) {
        "user" -> Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Column(horizontalAlignment = Alignment.End) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    shape = RoundedCornerShape(22.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    modifier = Modifier.widthIn(max = 360.dp)
                ) {
                    Text(
                        text = message.content,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = remember(message.id) { formatTime(message.createdAtMs) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 4.dp)
                )
            }
        }
        "tool" -> ToolRow(message)
        else -> AssistantBubble(text = message.content, timestampMs = message.createdAtMs)
    }
}

private fun formatTime(ms: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

@Composable
private fun AssistantBubble(text: String, trailingCursorAlpha: Float? = null, timestampMs: Long? = null) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shadowElevation = 0.dp
            ) {
                MarkdownText(text = text, modifier = Modifier.padding(14.dp), trailingCursorAlpha = trailingCursorAlpha)
            }
            if (timestampMs != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = remember(timestampMs) { formatTime(timestampMs) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun ToolRow(message: MessageRecord) {
    var expanded by remember(message.id) { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(targetValue = if (expanded) 180f else 0f, label = "toolChevron")
    val full = message.content
    val preview = if (full.length > 20_000) full.take(20_000) + "\n[display truncated]" else full
    Card(
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = if (message.content.startsWith("error:")) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp).animateContentSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (message.content.startsWith("error:")) Icons.Filled.Error else Icons.Filled.Build,
                    contentDescription = null,
                    tint = if (message.content.startsWith("error:")) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = message.toolName ?: "tool",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (message.content.startsWith("error:")) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = chevronRotation }
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (expanded) preview else preview.take(700),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 7
            )
            if (!expanded && preview.length > 700) {
                Text(
                    text = "…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}