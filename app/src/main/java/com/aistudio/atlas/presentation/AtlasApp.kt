package com.aistudio.atlas.presentation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Surface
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
import androidx.compose.material3.Shapes
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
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


private val OpenCodeDark = darkColorScheme(
    primary = Color(0xFF4ADE80),
    onPrimary = Color(0xFF052E12),
    primaryContainer = Color(0xFF14532D),
    onPrimaryContainer = Color(0xFFBBF7D0),
    secondary = Color(0xFFA3E635),
    onSecondary = Color(0xFF1A2E05),
    secondaryContainer = Color(0xFF365314),
    onSecondaryContainer = Color(0xFFD9F99D),
    tertiary = Color(0xFF2DD4BF),
    onTertiary = Color(0xFF04211D),
    tertiaryContainer = Color(0xFF134E4A),
    onTertiaryContainer = Color(0xFF99F6E4),
    background = Color(0xFF0A0C0A),
    onBackground = Color(0xFFE8EAE6),
    surface = Color(0xFF0A0C0A),
    onSurface = Color(0xFFE8EAE6),
    surfaceVariant = Color(0xFF171A17),
    onSurfaceVariant = Color(0xFF9AA39B),
    surfaceContainerLowest = Color(0xFF060706),
    surfaceContainerLow = Color(0xFF111311),
    surfaceContainer = Color(0xFF171A17),
    surfaceContainerHigh = Color(0xFF1E221E),
    surfaceContainerHighest = Color(0xFF262B26),
    outline = Color(0xFF3A4038),
    outlineVariant = Color(0xFF262B26),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF450A0A),
    onErrorContainer = Color(0xFFFECACA)
)

private val OpenCodeLight = lightColorScheme(
    primary = Color(0xFF16A34A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCFCE7),
    onPrimaryContainer = Color(0xFF14532D),
    secondary = Color(0xFF65A30D),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFECFCCB),
    onSecondaryContainer = Color(0xFF365314),
    tertiary = Color(0xFF0D9488),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCCFBF1),
    onTertiaryContainer = Color(0xFF134E4A),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF111613),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111613),
    surfaceVariant = Color(0xFFF3F5F3),
    onSurfaceVariant = Color(0xFF5F6B62),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F8F7),
    surfaceContainer = Color(0xFFF0F2F0),
    surfaceContainerHigh = Color(0xFFE8ECE8),
    surfaceContainerHighest = Color(0xFFDDE3DD),
    outline = Color(0xFF9AA39B),
    outlineVariant = Color(0xFFDDE3DD),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF991B1B)
)

private val OpenCodeShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AtlasApp(viewModel: AtlasViewModel) {
    // OpenCode-style palette: fixed green-on-black terminal look, light/dark follows the system.
    val colorScheme = if (isSystemInDarkTheme()) OpenCodeDark else OpenCodeLight
    var tabName by rememberSaveable { mutableStateOf(MainTab.CHAT.name) }
    val tab = runCatching { MainTab.valueOf(tabName) }.getOrDefault(MainTab.CHAT)

    MaterialTheme(colorScheme = colorScheme, shapes = OpenCodeShapes) {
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
                            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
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