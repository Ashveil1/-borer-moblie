package com.aistudio.atlas.presentation.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.aistudio.atlas.R
import com.aistudio.atlas.data.provider.ReasoningSupport
import com.aistudio.atlas.domain.model.AppSettings
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.presentation.AtlasViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    viewModel: AtlasViewModel,
    settings: AppSettings,
    onDismiss: () -> Unit,
    onApply: (provider: ProviderConfig, model: String, reasoningEffort: String) -> Unit
) {
    val isThai = LocalConfiguration.current.locales[0].language == "th"
    var selectedId by remember {
        mutableStateOf(settings.activeProvider()?.id ?: settings.providers.firstOrNull()?.id.orEmpty())
    }
    val selectedProvider = settings.providers.firstOrNull { it.id == selectedId } ?: settings.providers.firstOrNull()
    var modelText by remember(selectedId) { mutableStateOf(selectedProvider?.model.orEmpty()) }
    var effort by remember(selectedId) { mutableStateOf(selectedProvider?.reasoningEffort ?: "auto") }
    var fetchedModels by remember(selectedId) { mutableStateOf<List<String>>(emptyList()) }
    var fetching by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf<String?>(null) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(
                text = if (isThai) "\u0e40\u0e25\u0e37\u0e2d\u0e01\u0e42\u0e21\u0e40\u0e14\u0e25\u0e41\u0e25\u0e30\u0e23\u0e30\u0e14\u0e31\u0e1a\u0e04\u0e27\u0e32\u0e21\u0e40\u0e02\\u0e49\\u0e32\\u0e43\\u0e08" else "Model and reasoning effort",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = if (isThai) "\u0e1c\u0e39\u0e49\u0e43\u0e2b\u0e49\u0e1a\u0e23\u0e34\u0e01\u0e32\u0e23" else "Provider",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 150.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(settings.providers.sortedByDescending { it.id == selectedId }, key = { it.id }) { provider ->
                    val selected = provider.id == selectedId
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth().clickable { selectedId = provider.id }
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected, onClick = { selectedId = provider.id })
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(provider.name.ifBlank { provider.id }, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                                Text(
                                    provider.model.ifBlank { provider.kind.label },
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = modelText,
                onValueChange = { modelText = it },
                label = { Text(stringResource(R.string.model)) },
                shape = RoundedCornerShape(16.dp),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    enabled = !fetching && selectedProvider != null,
                    onClick = {
                        val provider = selectedProvider ?: return@OutlinedButton
                        fetching = true
                        fetchError = null
                        viewModel.fetchModels(
                            provider = provider.copy(model = modelText.trim()),
                            onResult = { list ->
                                fetchedModels = list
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
                    Spacer(Modifier.width(10.dp))
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                }
            }
            if (fetchError != null) {
                Spacer(Modifier.height(8.dp))
                Text(fetchError.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (fetchedModels.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 170.dp)) {
                    items(fetchedModels, key = { it }) { item ->
                        Text(
                            text = item,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth()
                                .clickable { modelText = item }
                                .padding(vertical = 9.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = if (isThai) "\u0e04\u0e27\u0e32\u0e21\u0e40\u0e02\u0e49\u0e32\u0e43\\u0e08 (reasoning effort)" else "Reasoning effort",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                ReasoningSupport.efforts.forEach { option ->
                    FilterChip(
                        selected = effort == option,
                        onClick = { effort = option },
                        label = { Text(option) }
                    )
                }
            }
            val candidate = selectedProvider?.copy(model = modelText.trim(), reasoningEffort = effort.trim().lowercase())
            if (candidate != null && effort != "auto" && effort != "off" && !ReasoningSupport.supports(candidate)) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (isThai) "\u0e42\u0e21\u0e40\u0e14\u0e25\\u0e19\\u0e35\\u0e49\\u0e44\\u0e21\\u0e48\\u0e23\\u0e2d\\u0e07\\u0e23\\u0e31\\u0e1a reasoning effort \\u0e04\\u0e48\\u0e32\\u0e19\\u0e35\\u0e49\\u0e08\\u0e30\\u0e16\\u0e39\\u0e01\\u0e02\\u0e49\\u0e32\\u0e21" else "This provider/model does not accept reasoning effort; it will be ignored.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(20.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                Spacer(Modifier.width(8.dp))
                Button(
                    enabled = selectedProvider != null && modelText.isNotBlank(),
                    onClick = {
                        val provider = selectedProvider ?: return@Button
                        onApply(provider, modelText.trim(), effort.trim().lowercase())
                    }
                ) { Text(stringResource(R.string.save)) }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}