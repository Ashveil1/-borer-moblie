package com.aistudio.atlas

import com.aistudio.atlas.data.search.WebSearchService
import com.aistudio.atlas.data.shell.RootShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellCommandTest {
    @Test
    fun sanitizeDistro() {
        assertEquals("arch", RootShell.sanitizeDistro(" Arch "))
        assertEquals("ubuntu", RootShell.sanitizeDistro("ubuntu"))
        assertEquals("arch", RootShell.sanitizeDistro("../etc/passwd"))
        assertEquals("arch", RootShell.sanitizeDistro("a; rm -rf /"))
    }

    @Test
    fun shellQuote() {
        assertEquals("'plain'", RootShell.shellQuote("plain"))
        assertEquals("'a'\\''b'", RootShell.shellQuote("a'b"))
    }

    @Test
    fun chrootCommand() {
        assertEquals(
            "chroot-distro command arch 'echo hi'",
            RootShell.chrootCommand("arch", "echo hi")
        )
    }
}

class WebSearchParseTest {
    @Test
    fun tinyFishParse() {
        val body = """{"query":"x","results":[{"title":"T1","url":"https://example.com/1","snippet":"S1"},{"title":"","url":"https://example.com/2","snippet":"skip"}]}"""
        val hits = WebSearchService.parseTinyFish(body)
        assertEquals(1, hits.size)
        assertEquals("T1", hits[0].title)
        assertEquals("https://example.com/1", hits[0].url)
        assertEquals("S1", hits[0].snippet)
    }

    @Test
    fun ddgParse() {
        val html = """
            <html><body>
            <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fpage&amp;rut=abc">Example Title</a>
            <a class="result__snippet" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fpage">A <b>snippet</b> here</a>
            </body></html>
        """.trimIndent()
        val hits = WebSearchService.parseDdg(html)
        assertEquals(1, hits.size)
        assertEquals("Example Title", hits[0].title)
        assertEquals("https://example.com/page", hits[0].url)
        assertTrue(hits[0].snippet.contains("snippet"))
    }

    @Test
    fun stripHtmlRemovesScriptsAndTags() {
        val text = WebSearchService.stripHtml("<html><head><style>x{}</style></head><body><script>bad()</script><p>Hello <b>world</b></p></body></html>")
        assertEquals("Hello world", text)
        assertTrue(WebSearchService.isHttpUrl("https://example.com"))
        assertTrue(!WebSearchService.isHttpUrl("file:///etc/passwd"))
    }
}