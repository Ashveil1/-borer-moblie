package com.aistudio.atlas.presentation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Surface
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aistudio.atlas.R
import com.aistudio.atlas.presentation.chat.ChatScreen
import com.aistudio.atlas.presentation.history.HistoryScreen
import com.aistudio.atlas.presentation.settings.SettingsScreen

private enum class MainTab(val labelRes: Int, val icon: ImageVector) {
    CHAT(R.string.tab_chat, Icons.AutoMirrored.Filled.Chat),
    HISTORY(R.string.tab_history, Icons.Filled.History),
    SETTINGS(R.string.tab_settings, Icons.Filled.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AtlasApp(viewModel: AtlasViewModel) {
    // Material You: follow the system wallpaper palette on Android 12+,
    // stock baseline schemes on older Android versions.
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colorScheme = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (dark) {
        darkColorScheme()
    } else {
        lightColorScheme()
    }
    var tabName by rememberSaveable { mutableStateOf(MainTab.CHAT.name) }
    val tab = runCatching { MainTab.valueOf(tabName) }.getOrDefault(MainTab.CHAT)

    MaterialTheme(colorScheme = colorScheme) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                                Icon(
                                    Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(6.dp).size(18.dp)
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                        }
                    },
                    actions = {
                        if (tab == MainTab.CHAT) {
                            IconButton(onClick = { viewModel.newChat() }) {
                                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.new_chat))
                            }
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar {
                    MainTab.entries.forEach { entry ->
                        NavigationBarItem(
                            selected = tab == entry,
                            onClick = { tabName = entry.name },
                            icon = { Icon(entry.icon, contentDescription = stringResource(entry.labelRes)) },
                            label = { Text(stringResource(entry.labelRes)) }
                        )
                    }
                }
            }
        ) { padding ->
            // Scaffold reserves the bottom navigation bar height inside the content padding.
            // The screens lift themselves by the full IME height, so subtract the overlap
            // to land exactly on the keyboard instead of one navigation bar too high.
            val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
            val imeBottom = with(LocalDensity.current) { imeBottomPx.toDp() }
            val bottomInset = (padding.calculateBottomPadding() - imeBottom).coerceAtLeast(0.dp)
            Box(modifier = Modifier.padding(top = padding.calculateTopPadding(), bottom = bottomInset)) {
                Box(
                    modifier = Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            listOf(
                                MaterialTheme.colorScheme.surface,
                                MaterialTheme.colorScheme.surfaceContainer
                            )
                        )
                    )
                )
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(220)) },
                    label = "mainTab"
                ) { selectedTab ->
                    when (selectedTab) {
                        MainTab.CHAT -> ChatScreen(
                            viewModel = viewModel,
                            onOpenHistory = { tabName = MainTab.HISTORY.name }
                        )
                        MainTab.HISTORY -> HistoryScreen(
                            viewModel = viewModel,
                            onOpenChat = { tabName = MainTab.CHAT.name }
                        )
                        MainTab.SETTINGS -> SettingsScreen(viewModel = viewModel)
                    }
                }
            }
        }
    }
}