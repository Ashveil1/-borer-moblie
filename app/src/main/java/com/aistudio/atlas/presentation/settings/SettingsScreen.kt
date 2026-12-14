package com.aistudio.atlas.presentation.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aistudio.atlas.R
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.presentation.AtlasViewModel

@Composable
fun SettingsScreen(viewModel: AtlasViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val isThai = LocalConfiguration.current.locales[0].language == "th"

    var tinyKey by remember { mutableStateOf(settings.tinyFishApiKey) }
    var distro by remember { mutableStateOf(settings.distro) }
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
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item { Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleLarge) }

        item {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.provider_section), style = MaterialTheme.typography.titleMedium)
                    settings.providers.forEach { provider ->
                        val isActive = provider.id == settings.activeProviderId
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(provider.name.ifBlank { provider.id }, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = provider.kind.label + " · " + provider.model.ifBlank { "(no model)" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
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
                                TextButton(onClick = {
                                    viewModel.saveSettings(settings.copy(activeProviderId = provider.id))
                                }) { Text(stringResource(R.string.set_active)) }
                            }
                            TextButton(onClick = { editing = provider }) {
                                Text(if (isThai) "แก้" else "Edit")
                            }
                            if (settings.providers.size > 1) {
                                TextButton(onClick = {
                                    val remaining = settings.providers.filterNot { it.id == provider.id }
                                    viewModel.saveSettings(
                                        settings.copy(
                                            providers = remaining,
                                            activeProviderId = if (isActive) remaining.firstOrNull()?.id else settings.activeProviderId
                                        )
                                    )
                                }) { Text(stringResource(R.string.delete_provider)) }
                            }
                        }
                    }
                    Button(onClick = { adding = true }) { Text(stringResource(R.string.add_provider)) }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.search_section), style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = tinyKey,
                        onValueChange = { tinyKey = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.tinyfish_key)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = distro,
                        onValueChange = { distro = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.distro)) },
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = {
                            viewModel.saveSettings(
                                settings.copy(
                                    tinyFishApiKey = tinyKey.trim(),
                                    distro = distro.trim().ifBlank { "arch" }
                                )
                            )
                            saved = true
                        }) { Text(stringResource(R.string.save)) }
                        if (saved) {
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(R.string.saved), color = MaterialTheme.colorScheme.primary)
                        }
                    }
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
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.height(18.dp).width(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.working))
                        }
                    }
                    if (shellText != null) {
                        Card(colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Text(
                                text = shellText.orEmpty(),
                                modifier = Modifier.padding(12.dp),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        }
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.permissions_section), style = MaterialTheme.typography.titleMedium)
                    permissionRows.forEach { (permission, en, th) ->
                        val granted = remember(permTick, permission) {
                            ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(if (isThai) th else en, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = permission.removePrefix("android.permission."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = if (granted) stringResource(R.string.granted) else stringResource(R.string.not_granted),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 8.dp)
                            )
                            if (!granted) {
                                OutlinedButton(onClick = { permissionLauncher.launch(permission) }) {
                                    Text(stringResource(R.string.grant))
                                }
                            }
                        }
                    }
                    OutlinedButton(onClick = {
                        val intent = Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:" + context.packageName)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }) { Text(stringResource(R.string.open_app_settings)) }
                }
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