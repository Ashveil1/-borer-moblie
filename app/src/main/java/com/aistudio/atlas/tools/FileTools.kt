package com.aistudio.atlas.tools

import com.aistudio.atlas.domain.model.ToolDef
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.tools.AtlasTool
import com.aistudio.atlas.domain.tools.Schemas
import com.aistudio.atlas.domain.tools.ToolContext
import com.aistudio.atlas.domain.tools.bool
import com.aistudio.atlas.domain.tools.intOrNull
import com.aistudio.atlas.domain.tools.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

object WorkspacePaths {
    fun resolve(workspace: File, path: String): File {
        val clean = path.trim().ifBlank { "." }
        val root = workspace.canonicalFile
        val target = File(root, clean).canonicalFile
        require(target.path == root.path || target.path.startsWith(root.path + File.separator)) {
            "path must stay inside the Atlas workspace: $path"
        }
        return target
    }

    fun relative(workspace: File, file: File): String {
        val root = workspace.canonicalFile.path
        val path = file.canonicalFile.path
        return if (path == root) "." else path.removePrefix("$root/")
    }
}

private fun readTextLimited(file: File, maxBytes: Int = 4 * 1024 * 1024): String {
    val bytes = file.readBytes()
    require(bytes.size <= maxBytes) { "file is too large (${bytes.size} bytes, limit $maxBytes)" }
    val sample = bytes.take(8192)
    require(sample.none { it.toInt() == 0 }) { "file looks binary; fs_read only reads text" }
    return bytes.toString(Charsets.UTF_8)
}

class FsListTool : AtlasTool {
    override val def = ToolDef(
        "fs_list",
        "List entries in a workspace directory (or the workspace root when path is omitted).",
        Schemas.obj(buildJsonObject { put("path", Schemas.str("Directory path inside workspace, default workspace root")) })
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val dir = WorkspacePaths.resolve(ctx.workspace, args.str("path", "."))
        if (!dir.exists()) return@withContext ToolResult.err("error: path does not exist: ${args.str("path")}")
        if (!dir.isDirectory) return@withContext ToolResult.err("error: path is not a directory: ${WorkspacePaths.relative(ctx.workspace, dir)}")
        val entries = dir.listFiles().orEmpty()
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
        val lines = entries.take(500).map { file ->
            val kind = if (file.isDirectory) "dir " else "file"
            val size = if (file.isFile) " ${file.length()}b" else ""
            "$kind ${WorkspacePaths.relative(ctx.workspace, file)}$size"
        }
        ToolResult.ok(
            if (lines.isEmpty()) "(empty directory)"
            else lines.joinToString("\n") + if (entries.size > 500) "\n[truncated at 500 entries]" else ""
        )
    }
}

class FsReadTool : AtlasTool {
    override val def = ToolDef(
        "fs_read",
        "Read a text file from the workspace. Use offsetLines/limitLines for large files.",
        Schemas.obj(buildJsonObject {
            put("path", Schemas.str("File path inside workspace"))
            put("offsetLines", Schemas.int("First line to return, 1-based (default 1)"))
            put("limitLines", Schemas.int("Max lines to return (default 400)"))
        }, listOf("path"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val file = WorkspacePaths.resolve(ctx.workspace, args.str("path"))
        if (!file.isFile) return@withContext ToolResult.err("error: file not found: ${args.str("path")}")
        val text = try {
            readTextLimited(file)
        } catch (e: Exception) {
            return@withContext ToolResult.err("error: ${e.message}")
        }
        val lines = text.split("\n")
        val offset = (args.intOrNull("offsetLines") ?: 1).coerceAtLeast(1)
        val limit = (args.intOrNull("limitLines") ?: 400).coerceIn(1, 2000)
        val from = (offset - 1).coerceAtMost(lines.size)
        val slice = lines.drop(from).take(limit)
        ToolResult.ok(
            "File ${WorkspacePaths.relative(ctx.workspace, file)} (${lines.size} lines, showing $offset-${from + slice.size}):\n" +
                slice.joinToString("\n")
        )
    }
}

class FsWriteTool : AtlasTool {
    override val def = ToolDef(
        "fs_write",
        "Create or overwrite a text file in the workspace (parent folders are created).",
        Schemas.obj(buildJsonObject {
            put("path", Schemas.str("File path inside workspace"))
            put("content", Schemas.str("Full file content"))
        }, listOf("path", "content"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val file = WorkspacePaths.resolve(ctx.workspace, args.str("path"))
        if (file.isDirectory) return@withContext ToolResult.err("error: path is a directory: ${args.str("path")}")
        file.parentFile?.mkdirs()
        val content = args.str("content")
        file.writeText(content, Charsets.UTF_8)
        ToolResult.ok("Wrote ${WorkspacePaths.relative(ctx.workspace, file)} (${content.toByteArray(Charsets.UTF_8).size} bytes, ${content.count { it == '\n' } + if (content.isEmpty()) 0 else 1} lines).")
    }
}

class FsEditTool : AtlasTool {
    override val def = ToolDef(
        "fs_edit",
        "Replace exact text in a workspace file. Fails when the old text is missing, or occurs more than once unless replaceAll is true.",
        Schemas.obj(buildJsonObject {
            put("path", Schemas.str("File path inside workspace"))
            put("oldText", Schemas.str("Exact text to replace"))
            put("newText", Schemas.str("Replacement text"))
            put("replaceAll", Schemas.bool("Replace every occurrence (default false)"))
        }, listOf("path", "oldText", "newText"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val file = WorkspacePaths.resolve(ctx.workspace, args.str("path"))
        if (!file.isFile) return@withContext ToolResult.err("error: file not found: ${args.str("path")}")
        val oldText = args.str("oldText")
        if (oldText.isEmpty()) return@withContext ToolResult.err("error: oldText must not be empty")
        val newText = args.str("newText")
        val original = readTextLimited(file)
        val occurrences = original.split(oldText).size - 1
        if (occurrences == 0) return@withContext ToolResult.err("error: oldText was not found in ${WorkspacePaths.relative(ctx.workspace, file)}")
        val replaceAll = args.bool("replaceAll", false)
        if (occurrences > 1 && !replaceAll) {
            return@withContext ToolResult.err("error: oldText occurs $occurrences times; add context to make it unique or set replaceAll=true")
        }
        val updated = if (replaceAll) original.replace(oldText, newText) else original.replaceFirst(oldText, newText)
        file.writeText(updated, Charsets.UTF_8)
        ToolResult.ok("Edited ${WorkspacePaths.relative(ctx.workspace, file)}: replaced $occurrences occurrence(s).")
    }
}

class FsSearchTool : AtlasTool {
    override val def = ToolDef(
        "fs_search",
        "Search text inside workspace files. Returns matching lines as path:line:text.",
        Schemas.obj(buildJsonObject {
            put("path", Schemas.str("File or directory to search (default workspace root)"))
            put("query", Schemas.str("Plain text or regex to find"))
            put("regex", Schemas.bool("Treat query as a regular expression (default false)"))
        }, listOf("query"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val query = args.str("query").trim()
        if (query.isEmpty()) return@withContext ToolResult.err("error: fs_search needs a non-blank query")
        val useRegex = args.bool("regex", false)
        val regex = if (useRegex) {
            try { Regex(query) } catch (e: Exception) {
                return@withContext ToolResult.err("error: invalid regex: ${e.message}")
            }
        } else null
        val root = WorkspacePaths.resolve(ctx.workspace, args.str("path", "."))
        if (!root.exists()) return@withContext ToolResult.err("error: path does not exist: ${args.str("path", ".")}")
        val results = mutableListOf<String>()
        var scanned = 0
        root.walkTopDown().forEach { file ->
            if (results.size >= 100 || scanned >= 5000) return@forEach
            if (!file.isFile || file.length() > 1024 * 1024) return@forEach
            scanned++
            val text = try {
                val bytes = file.readBytes()
                if (bytes.take(4096).any { it.toInt() == 0 }) return@forEach
                bytes.toString(Charsets.UTF_8)
            } catch (_: Exception) {
                return@forEach
            }
            text.lineSequence().forEachIndexed { index, line ->
                if (results.size >= 100) return@forEachIndexed
                val hit = if (regex != null) regex.containsMatchIn(line) else line.contains(query)
                if (hit) {
                    results += "${WorkspacePaths.relative(ctx.workspace, file)}:${index + 1}:${line.trim().take(300)}"
                }
            }
        }
        ToolResult.ok(
            if (results.isEmpty()) "No matches for '$query' (scanned $scanned files)."
            else "Matches for '$query' (scanned $scanned files):\n" + results.joinToString("\n")
        )
    }
}

class FsGlobTool : AtlasTool {
    override val def = ToolDef(
        "fs_glob",
        "Find workspace files by glob pattern such as **/*.kt or notes/*.md.",
        Schemas.obj(buildJsonObject {
            put("pattern", Schemas.str("Glob pattern matched against workspace-relative paths"))
        }, listOf("pattern"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val pattern = args.str("pattern").trim()
        if (pattern.isEmpty()) return@withContext ToolResult.err("error: fs_glob needs a pattern")
        val matcher = java.nio.file.FileSystems.getDefault().getPathMatcher("glob:" + pattern.trimStart('/'))
        val matches = mutableListOf<String>()
        ctx.workspace.walkTopDown().forEach { file ->
            if (matches.size >= 500) return@forEach
            if (!file.isFile) return@forEach
            val rel = WorkspacePaths.relative(ctx.workspace, file)
            val path = java.nio.file.Paths.get(rel)
            if (matcher.matches(path) || matcher.matches(path.fileName)) matches += rel
        }
        ToolResult.ok(
            if (matches.isEmpty()) "No files match '$pattern'."
            else "Files matching '$pattern' (${matches.size}):\n" + matches.sorted().joinToString("\n")
        )
    }
}

class FsDeleteTool : AtlasTool {
    override val def = ToolDef(
        "fs_delete",
        "Delete a workspace file or directory. The workspace root itself cannot be deleted.",
        Schemas.obj(buildJsonObject { put("path", Schemas.str("Path inside workspace to delete")) }, listOf("path"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val file = WorkspacePaths.resolve(ctx.workspace, args.str("path"))
        if (file.canonicalFile == ctx.workspace.canonicalFile) {
            return@withContext ToolResult.err("error: refusing to delete the workspace root")
        }
        if (!file.exists()) return@withContext ToolResult.err("error: path does not exist: ${args.str("path")}")
        val wasDir = file.isDirectory
        val ok = if (wasDir) file.deleteRecursively() else file.delete()
        if (!ok) return@withContext ToolResult.err("error: failed to delete ${WorkspacePaths.relative(ctx.workspace, file)}")
        ToolResult.ok("Deleted ${if (wasDir) "directory" else "file"} ${WorkspacePaths.relative(ctx.workspace, file)}.")
    }
}

class FsMoveTool : AtlasTool {
    override val def = ToolDef(
        "fs_move",
        "Move or rename a workspace file or directory.",
        Schemas.obj(buildJsonObject {
            put("source", Schemas.str("Current path inside workspace"))
            put("destination", Schemas.str("New path inside workspace"))
        }, listOf("source", "destination"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val source = WorkspacePaths.resolve(ctx.workspace, args.str("source"))
        val destination = WorkspacePaths.resolve(ctx.workspace, args.str("destination"))
        if (!source.exists()) return@withContext ToolResult.err("error: source does not exist: ${args.str("source")}")
        if (destination.exists()) return@withContext ToolResult.err("error: destination already exists: ${args.str("destination")}")
        destination.parentFile?.mkdirs()
        val moved = source.renameTo(destination) || run {
            val copiedOk = if (source.isDirectory) {
                source.copyRecursively(destination, overwrite = false)
            } else {
                source.copyTo(destination, overwrite = false)
                true
            }
            copiedOk && source.deleteRecursively()
        }
        if (!moved) return@withContext ToolResult.err("error: failed to move ${args.str("source")} to ${args.str("destination")}")
        ToolResult.ok("Moved ${WorkspacePaths.relative(ctx.workspace, source)} -> ${WorkspacePaths.relative(ctx.workspace, destination)}.")
    }
}

fun fileTools(): List<com.aistudio.atlas.domain.tools.AtlasTool> = listOf(
    FsListTool(), FsReadTool(), FsWriteTool(), FsEditTool(),
    FsSearchTool(), FsGlobTool(), FsDeleteTool(), FsMoveTool()
)