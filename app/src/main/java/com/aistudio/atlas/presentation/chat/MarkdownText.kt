package com.aistudio.atlas.presentation.chat

import androidx.compose.foundation.background
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier, trailingCursorAlpha: Float? = null) {
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    val codeBackground = MaterialTheme.colorScheme.surfaceContainerHigh
    val linkColor = MaterialTheme.colorScheme.primary
    val baseColor = MaterialTheme.colorScheme.onSurface
    Column(modifier = modifier, verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
        blocks.forEachIndexed { blockIndex, block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.headlineLarge
                        2 -> MaterialTheme.typography.headlineMedium
                        3 -> MaterialTheme.typography.titleLarge
                        else -> MaterialTheme.typography.titleMedium
                    }
                    RichText(parseInline(block.text, codeBackground, linkColor), style)
                }
                is MarkdownBlock.Paragraph -> {
                    val annotated = parseInline(block.text, codeBackground, linkColor)
                    val display = if (trailingCursorAlpha != null && blockIndex == blocks.lastIndex && annotated.text.isNotEmpty()) {
                        buildAnnotatedString {
                            append(annotated)
                            addStyle(SpanStyle(color = baseColor.copy(alpha = trailingCursorAlpha)), annotated.text.length - 1, annotated.text.length)
                        }
                    } else {
                        annotated
                    }
                    RichText(display, MaterialTheme.typography.bodyMedium)
                }
                is MarkdownBlock.Quote -> Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max)) {
                    Box(
                        modifier = Modifier.width(4.dp).fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
                    )
                    Spacer(Modifier.width(12.dp))
                    RichText(
                        parseInline(block.text, codeBackground, linkColor),
                        MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
                is MarkdownBlock.CodeBlock -> Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        if (block.language.isNotBlank()) {
                            Text(
                                text = block.language,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 14.dp, top = 10.dp, end = 14.dp)
                            )
                        }
                        Text(
                            text = block.code,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
                is MarkdownBlock.BulletList -> Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    block.items.forEach { item ->
                        Row(modifier = Modifier.fillMaxWidth().padding(start = (item.indent * 16).dp)) {
                            if (item.checked != null) {
                                Icon(
                                    imageVector = if (item.checked) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                                    contentDescription = null,
                                    tint = if (item.checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp).padding(top = 1.dp)
                                )
                            } else {
                                Text(
                                    text = "•",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.width(24.dp)
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            RichText(
                                parseInline(item.text, codeBackground, linkColor),
                                MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                is MarkdownBlock.OrderedList -> Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    block.items.forEachIndexed { index, itemText ->
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "${index + 1}.",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.width(28.dp)
                            )
                            RichText(
                                parseInline(itemText, codeBackground, linkColor),
                                MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                is MarkdownBlock.Table -> Column {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        block.headers.forEachIndexed { colIndex, header ->
                            RichText(
                                parseInline(header, codeBackground, linkColor),
                                MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = alignOf(block.alignments.getOrNull(colIndex))
                                ),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    block.rows.forEach { row ->
                        Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                            row.forEachIndexed { colIndex, cell ->
                                RichText(
                                    parseInline(cell, codeBackground, linkColor),
                                    MaterialTheme.typography.bodySmall.copy(
                                        textAlign = alignOf(block.alignments.getOrNull(colIndex))
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
                MarkdownBlock.HorizontalRule -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

private fun alignOf(alignment: TableAlign?): TextAlign = when (alignment) {
    TableAlign.CENTER -> TextAlign.Center
    TableAlign.END -> TextAlign.End
    else -> TextAlign.Start
}

@Composable
private fun RichText(annotated: AnnotatedString, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    var layout by remember(annotated) { mutableStateOf<TextLayoutResult?>(null) }
    val uriHandler = LocalUriHandler.current
    Text(
        text = annotated,
        style = style,
        color = color,
        onTextLayout = { layout = it },
        modifier = modifier.pointerInput(annotated) {
            detectTapGestures { position ->
                val offset = layout?.getOffsetForPosition(position) ?: return@detectTapGestures
                annotated.getStringAnnotations("URL", offset, offset).firstOrNull()?.let { uriHandler.openUri(it.item) }
            }
        }
    )
}