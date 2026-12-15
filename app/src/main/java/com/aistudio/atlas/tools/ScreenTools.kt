package com.aistudio.atlas.tools

import android.graphics.BitmapFactory
import android.util.Base64
import com.aistudio.atlas.data.shell.RootShell
import com.aistudio.atlas.domain.model.ImageAttachment
import com.aistudio.atlas.domain.model.ToolDef
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.tools.AtlasTool
import com.aistudio.atlas.domain.tools.Schemas
import com.aistudio.atlas.domain.tools.ToolContext
import com.aistudio.atlas.domain.tools.intOrNull
import com.aistudio.atlas.domain.tools.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File

data class UiNode(
    val index: Int,
    val text: String,
    val contentDesc: String,
    val resourceId: String,
    val className: String,
    val bounds: String,
    val centerX: Int,
    val centerY: Int,
    val clickable: Boolean,
    val enabled: Boolean
)

object UiTreeParser {
    private val nodeRegex = Regex("""<node\s+([^>]*?)/?>""")
    private val attrRegex = Regex("""([\w-]+)="([^"]*)\"""")
    private val boundsRegex = Regex("""\[(\d+),(\d+)\]\[(\d+),(\d+)\]""")

    fun parse(xml: String): List<UiNode> {
        val nodes = mutableListOf<UiNode>()
        for (match in nodeRegex.findAll(xml)) {
            val attrs = attrRegex.findAll(match.groupValues[1]).associate { it.groupValues[1] to it.groupValues[2] }
            val text = attrs["text"].orEmpty()
            val desc = attrs["content-desc"].orEmpty()
            val clickable = attrs["clickable"] == "true"
            if (text.isBlank() && desc.isBlank() && !clickable) continue
            val bounds = attrs["bounds"].orEmpty()
            val point = boundsRegex.matchEntire(bounds)
            val centerX = point?.let { (it.groupValues[1].toInt() + it.groupValues[3].toInt()) / 2 } ?: 0
            val centerY = point?.let { (it.groupValues[2].toInt() + it.groupValues[4].toInt()) / 2 } ?: 0
            nodes += UiNode(
                index = nodes.size,
                text = text,
                contentDesc = desc,
                resourceId = attrs["resource-id"].orEmpty(),
                className = attrs["class"].orEmpty(),
                bounds = bounds,
                centerX = centerX,
                centerY = centerY,
                clickable = clickable,
                enabled = attrs["enabled"] != "false"
            )
        }
        return nodes
    }

    fun format(nodes: List<UiNode>, limit: Int = 150): String {
        if (nodes.isEmpty()) return "No visible nodes with text, description, or click handling on this screen."
        val shown = nodes.take(limit)
        val lines = shown.map { node ->
            val label = node.text.ifBlank { node.contentDesc }.replace("\n", " ").take(80)
            val extraDesc = if (node.contentDesc.isNotBlank() && node.text.isNotBlank()) " desc=\"${node.contentDesc.take(40)}\"" else ""
            val idPart = if (node.resourceId.isNotBlank()) " id=${node.resourceId.substringAfterLast('/')}" else ""
            "[${node.index}] \"$label\"$extraDesc$idPart center=(${node.centerX},${node.centerY}) bounds=${node.bounds} clickable=${node.clickable} enabled=${node.enabled} class=${node.className.substringAfterLast('.')}"
        }
        return buildString {
            appendLine("UI nodes (${shown.size} of ${nodes.size} shown):")
            appendLine(lines.joinToString("\n"))
            if (nodes.size > shown.size) appendLine("[truncated - interact with the first nodes or scroll the screen]")
        }.trim()
    }
}

private fun screenDir(ctx: ToolContext): File = File(ctx.workspace, ".atlas-screen").apply { mkdirs() }

// Root processes cannot write into this app's sandboxed dirs (SELinux categories),
// so captures go through /data/local/tmp via shell redirection and are read back by the app.
private const val TMP_DIR = "/data/local/tmp"

private fun formatAndroidResult(action: String, exitCode: Int, output: String): String =
    buildString {
        appendLine("$action exit=$exitCode")
        if (output.isNotBlank()) append(output.take(2000))
    }.trim()

class ScreenScreenshotTool : AtlasTool {
    override val def = ToolDef(
        "screen_screenshot",
        "Take a screenshot of the phone screen. The image is attached to your next turn for you to see (vision). Use it when you need to look at what is on screen.",
        Schemas.obj(buildJsonObject {})
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val stamp = System.currentTimeMillis()
        val tmpFile = File(TMP_DIR, "atlas-screen-$stamp.png")
        val result = ctx.shell.execAndroid("screencap -p > " + RootShell.shellQuote(tmpFile.absolutePath), timeoutSec = 30)
        if (result.exitCode != 0) {
            return@withContext ToolResult.err("error: screencap failed (exit=${result.exitCode}): ${result.output.take(1500)}")
        }
        val decoded = BitmapFactory.decodeFile(tmpFile.absolutePath)
        if (decoded == null) {
            ctx.shell.execAndroid("rm -f " + RootShell.shellQuote(tmpFile.absolutePath), timeoutSec = 15)
            return@withContext ToolResult.err("error: screenshot was captured to ${tmpFile.absolutePath} but the app could not read/decode it")
        }
        val width = decoded.width
        val height = decoded.height
        val scaled = if (width > 800) {
            val newHeight = (height * 800 / width).coerceAtLeast(1)
            BitmapFactory.decodeFile(tmpFile.absolutePath)?.let {
                val bitmap = android.graphics.Bitmap.createScaledBitmap(it, 800, newHeight, true)
                if (bitmap !== it) it.recycle()
                bitmap
            } ?: decoded
        } else {
            decoded
        }
        val bytes = ByteArrayOutputStream().also { scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, it) }.toByteArray()
        val finalWidth = scaled.width
        val finalHeight = scaled.height
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        val savedCopy = File(screenDir(ctx), "screen-$stamp.jpg")
        runCatching { savedCopy.writeBytes(bytes) }
        ctx.shell.execAndroid("rm -f " + RootShell.shellQuote(tmpFile.absolutePath), timeoutSec = 15)
        ToolResult(
            content = "Screenshot ${finalWidth}x${finalHeight} captured and attached for your vision. Saved at .atlas-screen/" + savedCopy.name + " in the workspace. Call screen_ui_tree for exact tap coordinates.",
            isError = false,
            images = listOf(ImageAttachment("image/jpeg", Base64.encodeToString(bytes, Base64.NO_WRAP)))
        )
    }
}

class ScreenUiTreeTool : AtlasTool {
    override val def = ToolDef(
        "screen_ui_tree",
        "Dump the Android UI hierarchy of the current screen as a numbered text list with exact tap centers. Use this to read screen text and to find coordinates for screen_tap.",
        Schemas.obj(buildJsonObject {})
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val tmpFile = File(TMP_DIR, "atlas-ui-" + System.currentTimeMillis() + ".xml")
        val result = ctx.shell.execAndroid("uiautomator dump " + RootShell.shellQuote(tmpFile.absolutePath), timeoutSec = 30)
        if (result.exitCode != 0) {
            return@withContext ToolResult.err("error: uiautomator dump failed (exit=${result.exitCode}): ${result.output.take(1500)}")
        }
        val xml = try {
            tmpFile.readText()
        } catch (e: Exception) {
            ctx.shell.execAndroid("rm -f " + RootShell.shellQuote(tmpFile.absolutePath), timeoutSec = 15)
            return@withContext ToolResult.err("error: UI hierarchy was dumped but the app could not read it: ${e::class.simpleName}: ${e.message}")
        }
        ctx.shell.execAndroid("rm -f " + RootShell.shellQuote(tmpFile.absolutePath), timeoutSec = 15)
        if (xml.isBlank()) {
            return@withContext ToolResult.err("error: UI hierarchy dump was empty (exit=${result.exitCode}): ${result.output.take(800)}")
        }
        val nodes = UiTreeParser.parse(xml)
        if (nodes.isEmpty()) {
            return@withContext ToolResult.err("error: UI hierarchy dump had no parseable nodes (${xml.length} bytes, head: ${xml.take(200).replace("\n", " ")})")
        }
        ToolResult.ok(UiTreeParser.format(nodes))
    }
}

class ScreenTapTool : AtlasTool {
    override val def = ToolDef(
        "screen_tap",
        "Tap the screen at exact pixel coordinates. Prefer centers from screen_ui_tree over guessing from a screenshot.",
        Schemas.obj(buildJsonObject {
            put("x", Schemas.int("X pixel coordinate"))
            put("y", Schemas.int("Y pixel coordinate"))
        }, listOf("x", "y"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val x = args.intOrNull("x") ?: return ToolResult.err("error: screen_tap needs integer x")
        val y = args.intOrNull("y") ?: return ToolResult.err("error: screen_tap needs integer y")
        if (x < 0 || y < 0 || x > 10000 || y > 10000) return ToolResult.err("error: coordinates out of range: ($x,$y)")
        val result = ctx.shell.execAndroid("input tap $x $y", timeoutSec = 30)
        val body = formatAndroidResult("tap ($x,$y)", result.exitCode, result.output)
        return if (result.exitCode == 0) ToolResult.ok(body + "\nCall screen_ui_tree or screen_screenshot to verify the result.") else ToolResult.err(body)
    }
}

class ScreenSwipeTool : AtlasTool {
    override val def = ToolDef(
        "screen_swipe",
        "Swipe on the screen from (x1,y1) to (x2,y2) over durationMs (default 300). Use for scrolling lists and pages.",
        Schemas.obj(buildJsonObject {
            put("x1", Schemas.int("Start X"))
            put("y1", Schemas.int("Start Y"))
            put("x2", Schemas.int("End X"))
            put("y2", Schemas.int("End Y"))
            put("durationMs", Schemas.int("Duration in milliseconds (default 300)"))
        }, listOf("x1", "y1", "x2", "y2"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val coords = listOf("x1", "y1", "x2", "y2").map { name ->
            args.intOrNull(name) ?: return ToolResult.err("error: screen_swipe needs integer $name")
        }
        if (coords.any { it < 0 || it > 10000 }) return ToolResult.err("error: swipe coordinates out of range")
        val duration = (args.intOrNull("durationMs") ?: 300).coerceIn(1, 10000)
        val result = ctx.shell.execAndroid("input swipe ${coords[0]} ${coords[1]} ${coords[2]} ${coords[3]} $duration", timeoutSec = 30)
        val body = formatAndroidResult("swipe (${coords[0]},${coords[1]})->(${coords[2]},${coords[3]}) ${duration}ms", result.exitCode, result.output)
        return if (result.exitCode == 0) ToolResult.ok(body + "\nCall screen_ui_tree or screen_screenshot to verify the result.") else ToolResult.err(body)
    }
}

class ScreenTypeTool : AtlasTool {
    override val def = ToolDef(
        "screen_type",
        "Type text into the currently focused field using Android input. Spaces and percent signs are handled; newlines become spaces (use screen_keyevent ENTER for a newline).",
        Schemas.obj(buildJsonObject { put("text", Schemas.str("Text to type")) }, listOf("text"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val text = args.str("text")
        if (text.isBlank()) return ToolResult.err("error: screen_type needs non-blank text")
        val encoded = text.replace("\n", " ").replace("%", "%%").replace(" ", "%s")
        val result = ctx.shell.execAndroid("input text " + RootShell.shellQuote(encoded), timeoutSec = 60)
        val body = formatAndroidResult("type ${text.length} chars", result.exitCode, result.output)
        return if (result.exitCode == 0) ToolResult.ok(body + "\nCall screen_ui_tree or screen_screenshot to verify the result.") else ToolResult.err(body)
    }
}

class ScreenKeyeventTool : AtlasTool {
    override val def = ToolDef(
        "screen_keyevent",
        "Send a hardware key event: BACK, HOME, ENTER, APP_SWITCH, DEL, ESCAPE, TAB, SPACE, MOVE_HOME, MOVE_END, or a numeric keycode.",
        Schemas.obj(buildJsonObject { put("key", Schemas.str("Key name or numeric keycode")) }, listOf("key"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val raw = args.str("key").trim().uppercase()
        val allowedNames = setOf("BACK", "HOME", "ENTER", "APP_SWITCH", "DEL", "ESCAPE", "TAB", "SPACE", "MOVE_HOME", "MOVE_END")
        val keyArg = when {
            raw in allowedNames -> raw
            Regex("^\\d{1,4}$").matches(raw) -> raw
            else -> return ToolResult.err("error: unsupported key '$raw' (use BACK/HOME/ENTER/APP_SWITCH/DEL/ESCAPE/TAB/SPACE/MOVE_HOME/MOVE_END or a numeric keycode)")
        }
        val result = ctx.shell.execAndroid("input keyevent $keyArg", timeoutSec = 30)
        val body = formatAndroidResult("keyevent $keyArg", result.exitCode, result.output)
        return if (result.exitCode == 0) ToolResult.ok(body + "\nCall screen_ui_tree or screen_screenshot to verify the result.") else ToolResult.err(body)
    }
}

class ScreenSizeTool : AtlasTool {
    override val def = ToolDef(
        "screen_size",
        "Report the current display size and density overrides (wm size / wm density).",
        Schemas.obj(buildJsonObject {})
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val result = ctx.shell.execAndroid("wm size; wm density", timeoutSec = 30)
        val body = formatAndroidResult("screen size", result.exitCode, result.output)
        return if (result.exitCode == 0) ToolResult.ok(body) else ToolResult.err(body)
    }
}

class ScreenLongPressTool : AtlasTool {
    override val def = ToolDef(
        "screen_long_press",
        "Press and hold at (x,y) for durationMs (default 800) using a stationary swipe. Use for long-press menus, text selection, and drag handles that need a sustained press.",
        Schemas.obj(buildJsonObject {
            put("x", Schemas.int("X pixel coordinate"))
            put("y", Schemas.int("Y pixel coordinate"))
            put("durationMs", Schemas.int("Hold duration in milliseconds (default 800)"))
        }, listOf("x", "y"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val x = args.intOrNull("x") ?: return ToolResult.err("error: screen_long_press needs integer x")
        val y = args.intOrNull("y") ?: return ToolResult.err("error: screen_long_press needs integer y")
        if (x < 0 || y < 0 || x > 10000 || y > 10000) return ToolResult.err("error: coordinates out of range: ($x,$y)")
        val duration = (args.intOrNull("durationMs") ?: 800).coerceIn(300, 5000)
        val result = ctx.shell.execAndroid("input swipe $x $y $x $y $duration", timeoutSec = 30)
        val body = formatAndroidResult("long press ($x,$y) ${duration}ms", result.exitCode, result.output)
        return if (result.exitCode == 0) ToolResult.ok(body + "\nCall screen_ui_tree or screen_screenshot to verify the result.") else ToolResult.err(body)
    }
}

class ScreenDoubleTapTool : AtlasTool {
    override val def = ToolDef(
        "screen_double_tap",
        "Double-tap at (x,y): two quick taps with a short gap, for zoom toggles and double-tap actions.",
        Schemas.obj(buildJsonObject {
            put("x", Schemas.int("X pixel coordinate"))
            put("y", Schemas.int("Y pixel coordinate"))
        }, listOf("x", "y"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val x = args.intOrNull("x") ?: return ToolResult.err("error: screen_double_tap needs integer x")
        val y = args.intOrNull("y") ?: return ToolResult.err("error: screen_double_tap needs integer y")
        if (x < 0 || y < 0 || x > 10000 || y > 10000) return ToolResult.err("error: coordinates out of range: ($x,$y)")
        val result = ctx.shell.execAndroid("input tap $x $y; sleep 0.15; input tap $x $y", timeoutSec = 30)
        val body = formatAndroidResult("double tap ($x,$y)", result.exitCode, result.output)
        return if (result.exitCode == 0) ToolResult.ok(body + "\nCall screen_ui_tree or screen_screenshot to verify the result.") else ToolResult.err(body)
    }
}

fun screenTools(): List<AtlasTool> = listOf(
    ScreenScreenshotTool(),
    ScreenUiTreeTool(),
    ScreenTapTool(),
    ScreenSwipeTool(),
    ScreenTypeTool(),
    ScreenKeyeventTool(),
    ScreenSizeTool(),
    ScreenLongPressTool(),
    ScreenDoubleTapTool()
)