package com.aistudio.atlas.presentation

import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DrawerValue
import androidx.compose.material.icons.filled.Menu
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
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
                    title = { Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge) },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Filled.Menu, contentDescription = if (isThai) "\u0e40\u0e1b\u0e34\u0e14\u0e40\u0e21\u0e19\u0e39" else "Open navigation menu")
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
            // Scaffold reserves the bottom navigation bar height inside the content padding.
            // The screens lift themselves by the full IME height, so subtract the overlap
            // to land exactly on the keyboard instead of one navigation bar too high.
            val density = LocalDensity.current
            val navBottom = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
            val imeBottom = with(density) { WindowInsets.ime.getBottom(density).toDp() }
            val bottomInset = maxOf(navBottom, imeBottom)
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
}
