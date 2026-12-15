package com.aistudio.atlas.presentation.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aistudio.atlas.R
import java.util.Calendar

@Composable
fun EmptyChatState(
    onShellCheck: () -> Unit,
    onNews: () -> Unit,
    onFiles: () -> Unit,
    onOpenHistory: () -> Unit
) {
    val isThai = LocalConfiguration.current.locales[0].language == "th"
    val hour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
    val greeting = when {
        hour < 5 -> if (isThai) "\u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35\u0e15\u0e2d\u0e19\u0e14\u0e36\u0e01" else "Good night"
        hour < 12 -> if (isThai) "\u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35\u0e15\u0e2d\u0e19\u0e40\u0e0a\u0e49\u0e32" else "Good morning"
        hour < 17 -> if (isThai) "\u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35\u0e15\u0e2d\u0e19\u0e1a\u0e48\u0e32\u0e22" else "Good afternoon"
        hour < 22 -> if (isThai) "\u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35\u0e15\u0e2d\u0e19\u0e40\u0e22\u0e47\u0e19" else "Good evening"
        else -> if (isThai) "\u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35\u0e15\u0e2d\u0e19\u0e14\u0e36\u0e01" else "Good night"
    }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }

    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().height(148.dp)) {
            Box(
                modifier = Modifier.size(170.dp)
                    .background(
                        Brush.radialGradient(
                            listOf(
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                Color.Transparent
                            )
                        ),
                        CircleShape
                    )
            )
            Box(
                modifier = Modifier.size(44.dp)
                    .offset(x = 64.dp, y = (-40).dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f), CircleShape)
            )
            Box(
                modifier = Modifier.size(28.dp)
                    .offset(x = (-72).dp, y = 34.dp)
                    .background(MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.8f), CircleShape)
            )
            Box(
                modifier = Modifier.size(14.dp)
                    .offset(x = 52.dp, y = 44.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
            )
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Icon(
                    Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(18.dp).size(36.dp)
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(text = greeting, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.chat_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        Spacer(Modifier.height(18.dp))
        SuggestionCard(
            visible = shown,
            index = 0,
            icon = Icons.Filled.Terminal,
            title = if (isThai) "\u0e40\u0e0a\u0e47\u0e01\u0e40\u0e0a\u0e25\u0e25\u0e4c\u0e41\u0e25\u0e30 distro" else "Check shell and distro",
            subtitle = if (isThai) "\u0e15\u0e23\u0e27\u0e08 su, chroot-distro \u0e41\u0e25\u0e30 Linux distro" else "Verify su, chroot-distro and the distro",
            onClick = onShellCheck
        )
        Spacer(Modifier.height(10.dp))
        SuggestionCard(
            visible = shown,
            index = 1,
            icon = Icons.Filled.Search,
            title = if (isThai) "\u0e04\u0e49\u0e19\u0e02\u0e48\u0e32\u0e27\u0e27\u0e31\u0e19\u0e19\u0e35\u0e49" else "Search today's news",
            subtitle = if (isThai) "\u0e04\u0e49\u0e19\u0e40\u0e27\u0e47\u0e1a\u0e41\u0e25\u0e49\u0e27\u0e2a\u0e23\u0e38\u0e1b\u0e1e\u0e23\u0e49\u0e2d\u0e21\u0e41\u0e2b\u0e25\u0e48\u0e07\u0e17\u0e35\u0e48\u0e21\u0e32" else "Search the web and summarize with sources",
            onClick = onNews
        )
        Spacer(Modifier.height(10.dp))
        SuggestionCard(
            visible = shown,
            index = 2,
            icon = Icons.Filled.Folder,
            title = if (isThai) "\u0e14\u0e39\u0e44\u0e1f\u0e25\u0e4c\u0e43\u0e19 workspace" else "Look at workspace files",
            subtitle = if (isThai) "\u0e2a\u0e33\u0e23\u0e27\u0e08\u0e44\u0e1f\u0e25\u0e4c\u0e41\u0e25\u0e30\u0e42\u0e1f\u0e25\u0e40\u0e14\u0e2d\u0e23\u0e4c\u0e43\u0e19\u0e40\u0e04\u0e23\u0e37\u0e48\u0e2d\u0e07\u0e21\u0e37\u0e2d" else "Browse files on this phone",
            onClick = onFiles
        )
        Spacer(Modifier.height(12.dp))
        AssistChip(onClick = onOpenHistory, label = { Text(stringResource(R.string.tab_history)) })
    }
}

@Composable
private fun SuggestionCard(
    visible: Boolean,
    index: Int,
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(durationMillis = 350, delayMillis = index * 90)) +
            slideInVertically(tween(durationMillis = 350, delayMillis = index * 90)) { it / 3 }
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
        ) {
            Row(modifier = Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(8.dp).size(20.dp)
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    Icons.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}