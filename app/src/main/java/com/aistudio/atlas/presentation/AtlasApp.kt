package com.aistudio.atlas.presentation

import com.aistudio.atlas.presentation.components.ModelPickerSheet
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DrawerValue
import androidx.compose.foundation.layout.height
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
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
    val isThai = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language == "th"
    val colorScheme = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (dark) {
        darkColorScheme()
    } else {
        lightColorScheme()
    }
    var tabName by rememberSaveable { mutableStateOf(MainTab.CHAT.name) }
    val tab = runCatching { MainTab.valueOf(tabName) }.getOrDefault(MainTab.CHAT)
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var showModelPicker by remember { mutableStateOf(false) }

    MaterialTheme(colorScheme = colorScheme) {
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(modifier = Modifier.width(280.dp)) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
                    }
                    HorizontalDivider()
                    MainTab.entries.forEach { entry ->
                        NavigationDrawerItem(
                            icon = { Icon(entry.icon, contentDescription = stringResource(entry.labelRes)) },
                            label = { Text(stringResource(entry.labelRes)) },
                            selected = tab == entry,
                            onClick = {
                                tabName = entry.name
                                scope.launch { drawerState.close() }
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        ) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    title = {
                        val active = settings.activeProvider()
                        val modelLabel = active?.model?.takeIf { it.isNotBlank() } ?: active?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.app_name)
                        val effortLabel = active?.reasoningEffort?.trim()?.lowercase()?.takeIf { it.isNotBlank() && it != "auto" }
                        TextButton(onClick = { showModelPicker = true }) {
                            Text(
                                modelLabel,
                                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (effortLabel != null) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    effortLabel,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(18.dp))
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
            }
        ) { padding ->
            val density = LocalDensity.current
            val navBottom = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
            val imeBottom = with(density) { WindowInsets.ime.getBottom(density).toDp() }
            val bottomInset = (navBottom - imeBottom).coerceAtLeast(0.dp)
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

    if (showModelPicker) {
        ModelPickerSheet(
            viewModel = viewModel,
            settings = settings,
            onDismiss = { showModelPicker = false },
            onApply = { provider, model, effort ->
                viewModel.saveSettings(
                    settings.copy(
                        activeProviderId = provider.id,
                        providers = settings.providers.map { existing ->
                            if (existing.id == provider.id) existing.copy(model = model, reasoningEffort = effort) else existing
                        }
                    )
                )
                showModelPicker = false
            }
        )
    }
    }
}
