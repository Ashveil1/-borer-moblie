package com.aistudio.atlas.presentation.settings

import android.Manifest
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aistudio.atlas.R
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.presentation.AtlasViewModel

@Composable
fun SettingsScreen(viewModel: AtlasViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val isThai = LocalConfiguration.current.locales[0].language == "th"

    var tinyKey by remember { mutableStateOf(settings.tinyFishApiKey) }
    var distro by remember { mutableStateOf(settings.distro) }
    var whsearchCmd by remember { mutableStateOf(settings.whsearchCommand) }
    var saved by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ProviderConfig?>(null) }
    var shellText by remember { mutableStateOf<String?>(null) }
    var shellBusy by remember { mutableStateOf(false) }
    var permTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(saved) {
        if (saved) {
            kotlinx.coroutines.delay(2000)
            saved = false
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permTick++
    }

    val permissionRows = remember {
        val rows = mutableListOf<Triple<String, String, String>>()
        rows += Triple(Manifest.permission.READ_CALENDAR, "Calendar (read)", "ปฏิทิน (อ่าน)")
        rows += Triple(Manifest.permission.WRITE_CALENDAR, "Calendar (write)", "ปฏิทิน (เขียน)")
        rows += Triple(Manifest.permission.READ_CONTACTS, "Contacts (read)", "รายชื่อ (อ่าน)")
        rows += Triple(Manifest.permission.WRITE_CONTACTS, "Contacts (write)", "รายชื่อ (เขียน)")
        rows += Triple(Manifest.permission.SEND_SMS, "SMS (send)", "SMS (ส่ง)")
        rows += Triple(Manifest.permission.CALL_PHONE, "Phone call", "โทรออก")
        rows += Triple(Manifest.permission.ACCESS_FINE_LOCATION, "Location", "ตำแหน่ง")
        rows += Triple(Manifest.permission.CAMERA, "Camera (torch/photos)", "กล้อง (ไฟฉาย/รูป)")
        if (Build.VERSION.SDK_INT >= 33) {
            rows += Triple(Manifest.permission.POST_NOTIFICATIONS, "Notifications", "การแจ้งเตือน")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            rows += Triple(Manifest.permission.READ_MEDIA_IMAGES, "Photos", "รูปภาพ")
        } else {
            rows += Triple(Manifest.permission.READ_EXTERNAL_STORAGE, "Photos (storage)", "รูปภาพ (ที่เก็บ)")
        }
        rows
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item { Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineSmall) }

        item {
            SettingsCard(title = stringResource(R.string.provider_section)) {
                settings.providers.forEach { provider ->
                    val isActive = provider.id == settings.activeProviderId
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                    ) {
                        androidx.compose.foundation.layout.Box(
                            modifier = Modifier.size(44.dp)
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            MaterialTheme.colorScheme.primaryContainer,
                                            MaterialTheme.colorScheme.tertiaryContainer
                                        )
                                    ),
                                    CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = provider.name.trim().firstOrNull()?.uppercase() ?: "?",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = provider.name.ifBlank { provider.id },
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1
                            )
                            Text(
                                text = provider.kind.label + " · " + provider.model.ifBlank { "(no model)" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            if (isActive) {
                                Text(
                                    text = stringResource(R.string.active),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        if (!isActive) {
                            OutlinedButton(onClick = {
                                viewModel.saveSettings(settings.copy(activeProviderId = provider.id))
                            }) { Text(stringResource(R.string.set_active)) }
                        }
                        IconButton(onClick = { editing = provider }) {
                            Icon(Icons.Filled.Edit, contentDescription = if (isThai) "แก้" else "Edit")
                        }
                        if (settings.providers.size > 1) {
                            IconButton(onClick = {
                                val remaining = settings.providers.filterNot { it.id == provider.id }
                                viewModel.saveSettings(
                                    settings.copy(
                                        providers = remaining,
                                        activeProviderId = if (isActive) remaining.firstOrNull()?.id else settings.activeProviderId
                                    )
                                )
                            }) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = stringResource(R.string.delete_provider)
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = { adding = true }) { Text(stringResource(R.string.add_provider)) }
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.search_section)) {
                SettingsField(
                    value = tinyKey,
                    onValueChange = { tinyKey = it },
                    label = stringResource(R.string.tinyfish_key),
                    password = true
                )
                Spacer(Modifier.height(12.dp))
                SettingsField(
                    value = distro,
                    onValueChange = { distro = it },
                    label = stringResource(R.string.distro)
                )
                Spacer(Modifier.height(12.dp))
                SettingsField(
                    value = whsearchCmd,
                    onValueChange = { whsearchCmd = it },
                    label = if (isThai) "คำสั่ง whsearch (MCP, ไม่บังคับ)" else "whsearch command (MCP, optional)",
                    placeholder = "whsearch"
                )
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        viewModel.saveSettings(
                            settings.copy(
                                tinyFishApiKey = tinyKey.trim(),
                                distro = distro.trim().ifBlank { "arch" },
                                whsearchCommand = whsearchCmd.trim()
                            )
                        )
                        saved = true
                    }) { Text(stringResource(R.string.save)) }
                    if (saved) {
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.saved), color = MaterialTheme.colorScheme.primary)
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        shellBusy = true
                        viewModel.checkShell { text ->
                            shellText = text
                            shellBusy = false
                        }
                    },
                    enabled = !shellBusy
                ) { Text(stringResource(R.string.shell_status)) }
                if (shellBusy) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(if (isThai) "กำลังตรวจเชลล์…" else "Checking shell\u2026")
                    }
                }
                AnimatedVisibility(
                    visible = shellText != null,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column {
                        Spacer(Modifier.height(12.dp))
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                        ) {
                            Text(
                                text = shellText.orEmpty(),
                                modifier = Modifier.padding(14.dp),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        }
                    }
                }
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.permissions_section)) {
                permissionRows.forEachIndexed { index, (permission, en, th) ->
                    val granted = remember(permTick, permission) {
                        ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (isThai) th else en, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = permission.removePrefix("android.permission."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (granted) {
                            Icon(
                                Icons.Filled.CheckCircle,
                                contentDescription = stringResource(R.string.granted),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.granted),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            OutlinedButton(onClick = { permissionLauncher.launch(permission) }) {
                                Text(stringResource(R.string.grant))
                            }
                        }
                    }
                    if (index < permissionRows.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = {
                    val intent = Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = ("package:" + context.packageName).toUri()
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }) { Text(stringResource(R.string.open_app_settings)) }
            }
        }
    }

    if (adding) {
        ProviderEditorDialog(
            viewModel = viewModel,
            initial = null,
            onDismiss = { adding = false },
            onSave = { config ->
                viewModel.saveSettings(
                    settings.copy(
                        providers = settings.providers + config,
                        activeProviderId = settings.activeProviderId ?: config.id
                    )
                )
                adding = false
            }
        )
    }
    val editingProvider = editing
    if (editingProvider != null) {
        ProviderEditorDialog(
            viewModel = viewModel,
            initial = editingProvider,
            onDismiss = { editing = null },
            onSave = { config ->
                viewModel.saveSettings(
                    settings.copy(providers = settings.providers.map { if (it.id == config.id) config else it })
                )
                editing = null
            }
        )
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SettingsField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    password: Boolean = false,
    placeholder: String? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        singleLine = true
    )
}