package com.aistudio.atlas

import com.aistudio.atlas.tools.UiTreeParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTreeParserTest {
    @Test
    fun parseFiltersAndCenters() {
        val xml = """
            <?xml version='1.0' encoding='utf-8'?>
            <hierarchy rotation="0">
              <node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="com.example" content-desc="" clickable="false" enabled="true" bounds="[0,0][720,1600]"/>
              <node index="1" text="Settings" resource-id="com.example:id/title" class="android.widget.TextView" package="com.example" content-desc="" clickable="false" enabled="true" bounds="[40,100][300,180]"/>
              <node index="2" text="" resource-id="" class="android.widget.ImageButton" package="com.example" content-desc="Back" clickable="true" enabled="true" bounds="[0,80][120,220]"/>
            </hierarchy>
        """.trimIndent()
        val nodes = UiTreeParser.parse(xml)
        assertEquals(2, nodes.size)
        assertEquals("Settings", nodes[0].text)
        assertEquals(170, nodes[0].centerX)
        assertEquals(140, nodes[0].centerY)
        assertEquals("Back", nodes[1].contentDesc)
        assertTrue(nodes[1].clickable)
        val formatted = UiTreeParser.format(nodes)
        assertTrue(formatted.contains("[0]"))
        assertTrue(formatted.contains("center=(170,140)"))
    }
}