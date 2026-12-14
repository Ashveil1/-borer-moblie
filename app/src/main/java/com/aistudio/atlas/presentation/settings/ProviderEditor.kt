package com.aistudio.atlas.presentation.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.aistudio.atlas.R
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.domain.model.ProviderKind
import com.aistudio.atlas.presentation.AtlasViewModel
import java.util.UUID

@Composable
fun ProviderEditorDialog(
    viewModel: AtlasViewModel,
    initial: ProviderConfig?,
    onDismiss: () -> Unit,
    onSave: (ProviderConfig) -> Unit
) {
    val isThai = LocalConfiguration.current.locales[0].language == "th"
    var name by remember(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var kind by remember(initial?.id) { mutableStateOf(initial?.kind ?: ProviderKind.OPENAI_COMPAT) }
    var baseUrl by remember(initial?.id) { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var apiKey by remember(initial?.id) { mutableStateOf(initial?.apiKey.orEmpty()) }
    var model by remember(initial?.id) { mutableStateOf(initial?.model.orEmpty()) }
    var models by remember(initial?.id) { mutableStateOf<List<String>>(emptyList()) }
    var fetching by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf<String?>(null) }

    fun currentConfig(): ProviderConfig = ProviderConfig(
        id = initial?.id ?: UUID.randomUUID().toString(),
        name = name.trim(),
        kind = kind,
        baseUrl = baseUrl.trim(),
        apiKey = apiKey.trim(),
        model = model.trim()
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (initial == null) stringResource(R.string.add_provider)
                else if (isThai) "แก้ผู้ให้บริการ" else "Edit provider"
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.provider_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(stringResource(R.string.kind), style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProviderKind.entries.forEach { entry ->
                        FilterChip(
                            selected = kind == entry,
                            onClick = { kind = entry },
                            label = { Text(entry.label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text(stringResource(R.string.base_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text(stringResource(R.string.api_key)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text(stringResource(R.string.model)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        enabled = !fetching && baseUrl.isNotBlank(),
                        onClick = {
                            fetching = true
                            fetchError = null
                            val snapshot = currentConfig()
                            viewModel.fetchModels(
                                provider = snapshot,
                                onResult = { list ->
                                    models = list
                                    fetching = false
                                },
                                onError = { message ->
                                    fetchError = message
                                    fetching = false
                                }
                            )
                        }
                    ) { Text(stringResource(R.string.fetch_models)) }
                    if (fetching) {
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        CircularProgressIndicator(modifier = Modifier.height(18.dp))
                    }
                }
                if (fetchError != null) {
                    Text(
                        text = fetchError.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (models.isNotEmpty()) {
                    Text(
                        text = if (isThai) "โมเดลจากเซิร์ฟเวอร์ (แตะเพื่อใช้)" else "Models from server (tap to use)",
                        style = MaterialTheme.typography.labelMedium
                    )
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp)) {
                        items(models, key = { it }) { item ->
                            Text(
                                text = item,
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { model = item }
                                    .padding(vertical = 8.dp),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && baseUrl.isNotBlank() && model.isNotBlank(),
                onClick = { onSave(currentConfig()) }
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}