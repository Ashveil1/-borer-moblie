package com.aistudio.atlas.data.shell

import com.aistudio.atlas.domain.tools.ShellResult
import com.aistudio.atlas.domain.tools.ShellRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class RootShell(
    private val workspace: File,
    private val distroProvider: () -> String
) : ShellRunner {

    fun distro(): String = sanitizeDistro(distroProvider())

    override suspend fun exec(command: String, workSubdir: String, timeoutSec: Int, stdin: String?): ShellResult =
        withContext(Dispatchers.IO) {
            val cwd = resolveWorkdir(workSubdir)
            val fullCommand = "cd ${shellQuote(cwd.absolutePath)} && $command"
            val suCommand = chrootCommand(distro(), fullCommand)
            val argv = listOf("su", "-c", suCommand)
            val result = runProcess(argv, stdin, timeoutSec.coerceIn(5, 1800) * 1000L, cwd)
            ShellResult(
                exitCode = result.exitCode,
                output = result.output,
                mode = "chroot-distro (${distro()})",
                command = "su -c $suCommand"
            )
        }

    override suspend fun execAndroid(command: String, timeoutSec: Int): ShellResult = withContext(Dispatchers.IO) {
        val argv = listOf("su", "-c", command)
        val result = runProcess(argv, null, timeoutSec.coerceIn(5, 600) * 1000L, workspace)
        ShellResult(result.exitCode, result.output, "android-root", "su -c $command")
    }

    fun startInteractive(command: String, workSubdir: String = ""): Process {
        val cwd = resolveWorkdir(workSubdir)
        val fullCommand = "cd ${shellQuote(cwd.absolutePath)} && $command"
        return ProcessBuilder("su", "-c", chrootCommand(distro(), fullCommand))
            .directory(cwd)
            .redirectErrorStream(false)
            .start()
    }

    override suspend fun status(): String = withContext(Dispatchers.IO) {
        val distro = distro()
        val steps = buildString {
            appendLine("distro setting: $distro")
            appendLine("workspace: ${workspace.absolutePath}")
            appendLine()
            appendLine("[1] su identity")
            val idRun = runProcess(listOf("su", "-c", "id"), null, 20_000L, workspace)
            appendLine("exit=${idRun.exitCode} argv=su -c id")
            appendLine(idRun.output.ifBlank { "(empty)" })
            appendLine()
            appendLine("[2] chroot-distro binary")
            val whichRun = runProcess(listOf("su", "-c", "command -v chroot-distro; command -v busybox"), null, 20_000L, workspace)
            appendLine("exit=${whichRun.exitCode}")
            appendLine(whichRun.output.ifBlank { "(empty)" })
            appendLine()
            appendLine("[3] installed distros (chroot-distro list -i)")
            val listRun = runProcess(listOf("su", "-c", "chroot-distro list -i"), null, 30_000L, workspace)
            appendLine("exit=${listRun.exitCode}")
            appendLine(listRun.output.ifBlank { "(empty)" })
            appendLine()
            appendLine("[4] test command inside distro: echo atlas-ok && pwd && whoami")
            val test = exec("echo atlas-ok && pwd && whoami", timeoutSec = 30)
            appendLine("exit=${test.exitCode}")
            appendLine("command=${test.command}")
            appendLine(test.output.ifBlank { "(empty)" })
        }
        steps.trim()
    }

    private fun resolveWorkdir(workSubdir: String): File {
        val clean = workSubdir.trim().trimStart('/', '\\')
        val parts = clean.split('/', '\\').filter { it.isNotBlank() && it != "." }
        require(parts.none { it == ".." }) { "workdir must stay inside the workspace" }
        val dir = if (parts.isEmpty()) workspace else File(workspace, parts.joinToString("/"))
        return if (dir.isDirectory) dir else workspace
    }

    private data class ProcResult(val exitCode: Int, val output: String)

    private fun runProcess(argv: List<String>, stdin: String?, timeoutMs: Long, cwd: File): ProcResult {
        var process: Process? = null
        return try {
            val pb = ProcessBuilder(argv)
                .directory(if (cwd.isDirectory) cwd else workspace)
                .redirectErrorStream(true)
            process = pb.start()
            val proc = process
            val output = StringBuilder()
            val reader = Thread {
                try {
                    val buf = ByteArray(8192)
                    val input = proc.inputStream
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total <= MAX_OUTPUT_BYTES) {
                            synchronized(output) { output.append(String(buf, 0, n, Charsets.UTF_8)) }
                        }
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }
            if (stdin != null) {
                Thread {
                    try {
                        proc.outputStream.use { it.write(stdin.toByteArray(Charsets.UTF_8)) }
                    } catch (_: Exception) {
                    }
                }.apply { isDaemon = true; start() }
            } else {
                try { proc.outputStream.close() } catch (_: Exception) {}
            }
            val finished = proc.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                reader.join(1_000)
                ProcResult(-1, synchronized(output) { output.toString() }.trim() + "\n[timeout - process killed]")
            } else {
                reader.join(1_000)
                var text = synchronized(output) { output.toString() }
                if (text.length > MAX_OUTPUT_CHARS) text = text.take(MAX_OUTPUT_CHARS) + "\n[output truncated]"
                ProcResult(proc.exitValue(), text.trim())
            }
        } catch (e: Exception) {
            ProcResult(127, "failed to start '${argv.firstOrNull() ?: "?"}': ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        } finally {
            try { process?.destroy() } catch (_: Exception) {}
        }
    }

    companion object {
        private const val MAX_OUTPUT_BYTES = 512 * 1024
        private const val MAX_OUTPUT_CHARS = 100_000

        fun sanitizeDistro(raw: String): String {
            val clean = raw.trim().lowercase()
            return if (Regex("^[a-z0-9][a-z0-9_-]*$").matches(clean)) clean else "arch"
        }

        fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        fun chrootCommand(distro: String, command: String): String =
            "chroot-distro command " + sanitizeDistro(distro) + " " + shellQuote(command)
    }
}