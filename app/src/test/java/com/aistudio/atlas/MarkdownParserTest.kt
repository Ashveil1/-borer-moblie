package com.aistudio.atlas

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.aistudio.atlas.presentation.chat.MarkdownBlock
import com.aistudio.atlas.presentation.chat.TableAlign
import com.aistudio.atlas.presentation.chat.parseInline
import com.aistudio.atlas.presentation.chat.parseMarkdownBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun blocksParse() {
        val source = """
            # Title

            Hello **bold** world.

            - one
            - [x] done task
            - [ ] open task

            1. first
            2. second

            > quoted words

            ```kotlin
            val x = 1
            ```

            >after quote not table

            | Name | Score |
            | :--- | ---: |
            | Ann | 9 |

            ---
        """.trimIndent()
        val blocks = parseMarkdownBlocks(source)
        val heading = blocks.first() as MarkdownBlock.Heading
        assertEquals(1, heading.level)
        assertEquals("Title", heading.text)
        val paragraph = blocks[1] as MarkdownBlock.Paragraph
        assertTrue(paragraph.text.contains("**bold**"))
        val bullets = blocks.filterIsInstance<MarkdownBlock.BulletList>().first()
        assertEquals(3, bullets.items.size)
        assertEquals(null, bullets.items[0].checked)
        assertEquals(true, bullets.items[1].checked)
        assertEquals(false, bullets.items[2].checked)
        val ordered = blocks.filterIsInstance<MarkdownBlock.OrderedList>().first()
        assertEquals(listOf("first", "second"), ordered.items)
        val quote = blocks.filterIsInstance<MarkdownBlock.Quote>().first()
        assertEquals("quoted words", quote.text)
        val code = blocks.filterIsInstance<MarkdownBlock.CodeBlock>().first()
        assertEquals("kotlin", code.language)
        assertEquals("val x = 1", code.code)
        val table = blocks.filterIsInstance<MarkdownBlock.Table>().first()
        assertEquals(listOf("Name", "Score"), table.headers)
        assertEquals(TableAlign.START, table.alignments[0])
        assertEquals(TableAlign.END, table.alignments[1])
        assertEquals(listOf("Ann", "9"), table.rows[0])
        assertTrue(blocks.any { it is MarkdownBlock.HorizontalRule })
    }

    @Test
    fun unclosedCodeFenceToleratedWhileStreaming() {
        val blocks = parseMarkdownBlocks("```kotlin\nval x =")
        val code = blocks.filterIsInstance<MarkdownBlock.CodeBlock>().single()
        assertEquals("val x =", code.code)
    }

    @Test
    fun inlineFormattingAndLinks() {
        val annotated = parseInline(
            rawText = "a **bold** and *italic* and `code` and ~~gone~~ and [link](https://example.com) end",
            codeBackground = Color.Gray,
            linkColor = Color.Blue
        )
        assertEquals("a bold and italic and code and gone and link end", annotated.text)
        assertTrue(annotated.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(annotated.spanStyles.any { it.item.background == Color.Gray })
        assertEquals(listOf("https://example.com"), annotated.getStringAnnotations("URL", 0, annotated.text.length).map { it.item })
    }
}