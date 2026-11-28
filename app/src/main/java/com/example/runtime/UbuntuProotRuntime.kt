package com.example.runtime

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.data.BorerSettings
import com.example.data.ShellBackend
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.absoluteValue

data class ShellExecResult(
    val exitCode: Int?,
    val output: String,
    val timedOut: Boolean = false
)

data class ProotDiagnostics(
    val arch: String,
    val termuxInstalled: Boolean,
    val termuxPermissionGranted: Boolean,
    val suPath: String? = null
)

data class TermuxCommandResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int?,
    val err: Int,
    val errMsg: String?
)

class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val requestId = intent?.data?.lastPathSegment ?: return
        val deferred = UbuntuProotRuntime.pendingResults.remove(requestId) ?: return
        val bundle = intent.getBundleExtra("result")
        if (bundle == null) {
            deferred.complete(
                TermuxCommandResult(
                    stdout = "",
                    stderr = "",
                    exitCode = null,
                    err = -1,
                    errMsg = "No result bundle returned from Termux (check allow-external-apps=true in ~/.termux/termux.properties)."
                )
            )
            return
        }
        val hasExit = bundle.containsKey("exitCode")
        deferred.complete(
            TermuxCommandResult(
                stdout = bundle.getString("stdout").orEmpty(),
                stderr = bundle.getString("stderr").orEmpty(),
                exitCode = if (hasExit) bundle.getInt("exitCode") else null,
                err = bundle.getInt("err", 0),
                errMsg = bundle.getString("errmsg")
            )
        )
    }
}

object UbuntuProotRuntime {
    const val TERMUX_PACKAGE = "com.termux"
    const val TERMUX_SERVICE = "com.termux.app.RunCommandService"
    const val TERMUX_ACTION = "com.termux.RUN_COMMAND"
    const val TERMUX_PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val TERMUX_HOME = "/data/data/com.termux/files/home"

    internal val pendingResults = ConcurrentHashMap<String, CompletableDeferred<TermuxCommandResult>>()

    fun setupScript(distro: String = "ubuntu", rootfsPath: String = ""): String {
        val safeDistro = sanitizeDistro(distro)
        val cleanRootfs = rootfsPath.trim()
        val targetExpr = if (cleanRootfs.isNotBlank()) {
            shellQuoteSingle(cleanRootfs)
        } else {
            "\"/data/local/chroot/$safeDistro\""
        }
        return buildString {
            append("ROOTFS=$targetExpr; ")
            append("mkdir -p ~/.termux && (grep -qxF 'allow-external-apps=true' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps=true' >> ~/.termux/termux.properties); ")
            append("pkg update -y && pkg install -y curl tar; ")
            append("SU_BIN=\$(ls /system/bin/su /system/xbin/su /sbin/su /debug_ramdisk/su /su/bin/su /data/adb/ksu/bin/su /data/adb/ap/bin/su 2>/dev/null | head -n1); ")
            append("if [ -z \"\$SU_BIN\" ]; then SU_BIN=\$(command -v su 2>/dev/null || echo su); fi; ")
            append("sq() { printf \"'\"; printf '%s' \"\$1\" | sed \"s/'/'\\\"'\\\"'/g\"; printf \"'\"; }; ")
            append("R_Q=\$(sq \"\$ROOTFS\"); ")
            append("if \"\$SU_BIN\" -c \"sh -c '[ -x \\\"\\\$1/bin/bash\\\" ] || [ -x \\\"\\\$1/bin/sh\\\" ] || [ -L \\\"\\\$1/bin/sh\\\" ]' _ \$R_Q\" 2>/dev/null; then ")
            append("echo \"[borer] Existing rootfs detected at \$ROOTFS\"; ")
            append("else ")
            append("ARCH=\$(uname -m); ")
            append("case \"\$ARCH\" in aarch64|arm64) UARCH=arm64;; armv7*|armv8l) UARCH=armhf;; x86_64|amd64) UARCH=amd64;; *) echo \"Unsupported arch: \$ARCH\" >&2; exit 1;; esac; ")
            append("BASE_URL='https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release'; ")
            append("TAR_NAME=\$(curl -fsSL \"\$BASE_URL/\" | grep -oE \"ubuntu-base-24\\.04(\\.[0-9]+)?-base-\${UARCH}\\.tar\\.gz\" | sort -V | tail -n1); ")
            append("if [ -z \"\$TAR_NAME\" ]; then echo '[borer] Failed to resolve Ubuntu base rootfs tarball.' >&2; exit 1; fi; ")
            append("TAR_BIN=\$(command -v tar || echo tar); ")
            append("TMP_TAR=\"\$HOME/.\${TAR_NAME}\"; ")
            append("curl -fL \"\$BASE_URL/\$TAR_NAME\" -o \"\$TMP_TAR\" && ")
            append("T_Q=\$(sq \"\$TAR_BIN\"); F_Q=\$(sq \"\$TMP_TAR\"); ")
            append("unset LD_PRELOAD LD_LIBRARY_PATH && ")
            append("\"\$SU_BIN\" -c \"sh -c 'mkdir -p \\\"\\\$1\\\" && \\\"\\\$2\\\" -xpf \\\"\\\$3\\\" -C \\\"\\\$1\\\" --numeric-owner && mkdir -p \\\"\\\$1/proc\\\" \\\"\\\$1/sys\\\" \\\"\\\$1/dev\\\" \\\"\\\$1/dev/pts\\\" \\\"\\\$1/dev/shm\\\" \\\"\\\$1/tmp\\\" \\\"\\\$1/etc\\\" && chmod 1777 \\\"\\\$1/tmp\\\" \\\"\\\$1/dev/shm\\\" && rm -f \\\"\\\$1/etc/resolv.conf\\\" && printf \\\"nameserver 8.8.8.8\\\\nnameserver 1.1.1.1\\\\n\\\" > \\\"\\\$1/etc/resolv.conf\\\"' _ \$R_Q \$T_Q \$F_Q\" && ")
            append("rm -f \"\$TMP_TAR\"; ")
            append("fi")
        }
    }

    fun inspectEnvironment(context: Context, settings: BorerSettings): ProotDiagnostics {
        val arch = Build.SUPPORTED_ABIS.firstOrNull() ?: System.getProperty("os.arch").orEmpty()
        val termuxInstalled = isPackageInstalled(context, TERMUX_PACKAGE)
        val permGranted = ContextCompat.checkSelfPermission(context, TERMUX_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
        val suBin = resolveSuBinary(settings)?.absolutePath
        return ProotDiagnostics(
            arch = arch,
            termuxInstalled = termuxInstalled,
            termuxPermissionGranted = permGranted,
            suPath = suBin
        )
    }

    suspend fun exec(
        context: Context,
        command: String,
        cwd: File,
        env: Map<String, String>,
        timeoutMs: Long,
        stdin: String?,
        settings: BorerSettings
    ): ShellExecResult = when (settings.shellBackend) {
        ShellBackend.ANDROID_SH -> execAndroidSh(command, cwd, env, timeoutMs, stdin)
        ShellBackend.ROOT_SH -> execRootSh(context, command, cwd, env, timeoutMs, stdin, settings)
        ShellBackend.TERMUX_PROOT -> execTermuxChroot(context, command, env, timeoutMs, stdin, settings)
    }

    fun buildProcessBuilder(
        context: Context,
        command: String,
        cwd: File,
        env: Map<String, String>,
        settings: BorerSettings
    ): Result<ProcessBuilder> {
        return when (settings.shellBackend) {
            ShellBackend.ANDROID_SH -> {
                val pb = ProcessBuilder(resolveAndroidShell(), "-c", command)
                    .directory(cwd)
                    .redirectErrorStream(true)
                env.forEach { (k, v) -> pb.environment()[k] = v }
                Result.success(pb)
            }
            ShellBackend.ROOT_SH -> {
                runCatching {
                    val (pb, _) = createRootProcessBuilder(context, command, cwd, env, settings)
                    pb
                }
            }
            ShellBackend.TERMUX_PROOT -> {
                Result.failure(IllegalStateException("Termux chroot executes asynchronously via Termux RunCommandService"))
            }
        }
    }

    fun launchTermuxUbuntuSetup(
        context: Context,
        distro: String = "ubuntu",
        rootfsPath: String = ""
    ): Result<Unit> {
        if (!isPackageInstalled(context, TERMUX_PACKAGE)) {
            return Result.failure(IllegalStateException("Termux ($TERMUX_PACKAGE) is not installed on this device."))
        }
        if (ContextCompat.checkSelfPermission(context, TERMUX_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            return Result.failure(IllegalStateException("Termux RUN_COMMAND permission not granted."))
        }
        val script = "${setupScript(distro, rootfsPath)}; echo ''; echo '[borer] Chroot setup finished. You can return to Borer.'; exec bash"
        return runCatching {
            val intent = Intent().apply {
                setClassName(TERMUX_PACKAGE, TERMUX_SERVICE)
                action = TERMUX_ACTION
                putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", script))
                putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_HOME)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
                putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private suspend fun runProcessWithTimeout(
        pb: ProcessBuilder,
        timeoutMs: Long,
        stdin: String?
    ): ShellExecResult = withContext(Dispatchers.IO) {
        val proc = pb.start()
        val maxCapturedBytes = 8 * 1024 * 1024
        val outputLock = Any()
        val outputBuf = java.io.ByteArrayOutputStream()
        var truncatedByCap = false
        val readerThread = Thread {
            runCatching {
                val buf = ByteArray(4096)
                val stream = proc.inputStream
                while (!Thread.currentThread().isInterrupted) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    if (n > 0) synchronized(outputLock) {
                        val remaining = maxCapturedBytes - outputBuf.size()
                        if (remaining > 0) {
                            outputBuf.write(buf, 0, minOf(n, remaining))
                        } else if (!truncatedByCap) {
                            truncatedByCap = true
                        }
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val stdinThread = Thread {
            runCatching {
                if (stdin != null) {
                    proc.outputStream.bufferedWriter().use { it.write(stdin) }
                } else {
                    proc.outputStream.close()
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            val completed = withTimeoutOrNull(timeoutMs.coerceAtLeast(100L)) {
                while (!proc.waitFor(25, TimeUnit.MILLISECONDS)) {
                    ensureActive()
                }
                true
            } == true
            if (completed && isActive && !proc.isAlive) {
                runCatching { stdinThread.join(500) }
                runCatching { readerThread.join(1_000) }
                val output = synchronized(outputLock) {
                    val raw = outputBuf.toString(Charsets.UTF_8.name())
                    if (truncatedByCap) "$raw\n[output truncated at 8MB limit]" else raw
                }
                ShellExecResult(exitCode = proc.exitValue(), output = output, timedOut = false)
            } else {
                proc.destroyForcibly()
                runCatching { proc.waitFor(200, TimeUnit.MILLISECONDS) }
                runCatching { proc.inputStream.close() }
                runCatching { proc.outputStream.close() }
                stdinThread.interrupt()
                readerThread.interrupt()
                runCatching { readerThread.join(200) }
                val partial = synchronized(outputLock) {
                    val raw = outputBuf.toString(Charsets.UTF_8.name())
                    if (truncatedByCap) "$raw\n[output truncated at 8MB limit]" else raw
                }
                ShellExecResult(exitCode = null, output = partial, timedOut = true)
            }
        } finally {
            if (proc.isAlive) {
                runCatching { proc.destroyForcibly() }
            }
            runCatching { proc.inputStream.close() }
            runCatching { proc.outputStream.close() }
            stdinThread.interrupt()
            readerThread.interrupt()
        }
    }

    private suspend fun execAndroidSh(
        command: String,
        cwd: File,
        env: Map<String, String>,
        timeoutMs: Long,
        stdin: String?
    ): ShellExecResult = withContext(Dispatchers.IO) {
        try {
            val pb = ProcessBuilder(resolveAndroidShell(), "-c", command)
                .directory(cwd)
                .redirectErrorStream(true)
            env.forEach { (k, v) -> pb.environment()[k] = v }
            runProcessWithTimeout(pb, timeoutMs, stdin)
        } catch (t: Throwable) {
            ShellExecResult(exitCode = null, output = "[spawn error] ${t.message}")
        }
    }

    private suspend fun execRootSh(
        context: Context,
        command: String,
        cwd: File,
        env: Map<String, String>,
        timeoutMs: Long,
        stdin: String?,
        settings: BorerSettings
    ): ShellExecResult = withContext(Dispatchers.IO) {
        var tmpScript: File? = null
        try {
            val (pb, scriptFile) = createRootProcessBuilder(context, command, cwd, env, settings)
            tmpScript = scriptFile
            runProcessWithTimeout(pb, timeoutMs, stdin)
        } catch (t: Throwable) {
            val msg = t.message ?: t::class.simpleName.orEmpty()
            ShellExecResult(
                exitCode = null,
                output = "[root su error] $msg. Ensure device is rooted (Magisk / KernelSU / APatch) and grant superuser permission to Borer, or set a custom su binary path in Settings -> Runtime."
            )
        } finally {
            runCatching { tmpScript?.delete() }
        }
    }

    private fun createRootProcessBuilder(
        context: Context,
        command: String,
        cwd: File,
        env: Map<String, String>,
        settings: BorerSettings
    ): Pair<ProcessBuilder, File> {
        val customPath = settings.suBinaryPath.trim().takeIf { it.isNotBlank() }
        val suExec = customPath ?: resolveSuBinary(settings)?.absolutePath ?: "su"
        val cacheDir = context.cacheDir.apply { mkdirs() }
        val tmpScript = File.createTempFile("borer_root_", ".sh", cacheDir)
        val scriptBody = buildString {
            appendLine("cd ${shellQuoteSingle(cwd.absolutePath)} || exit 1")
            env.forEach { (k, v) ->
                val safeKey = k.replace(Regex("[^A-Za-z0-9_]"), "")
                if (safeKey.isNotEmpty()) {
                    appendLine("export $safeKey=${shellQuoteSingle(v)}")
                }
            }
            appendLine(command)
        }
        tmpScript.writeText(scriptBody, Charsets.UTF_8)

        val args = mutableListOf(suExec)
        if (settings.suMountMaster) {
            args.add("-mm")
        }
        val quotedPath = shellQuoteSingle(tmpScript.absolutePath)
        args.add("-c")
        args.add("sh $quotedPath; rc=\$?; rm -f $quotedPath; exit \$rc")

        val safeHostDir = if (cwd.exists() && cwd.isDirectory) cwd else cacheDir
        val pb = ProcessBuilder(args)
            .directory(safeHostDir)
            .redirectErrorStream(true)
        env.forEach { (k, v) -> pb.environment()[k] = v }
        return pb to tmpScript
    }

    fun resolveSuBinary(settings: BorerSettings): File? {
        val custom = settings.suBinaryPath.trim()
        if (custom.isNotEmpty()) {
            val f = File(custom)
            if (f.exists() && f.isFile) return f
        }
        val pathDirs = (System.getenv("PATH") ?: "")
            .split(':')
            .filter { it.isNotBlank() }
            .map { File(it, "su") }
        val known = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/su/bin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su"
        ).map { File(it) }
        return (pathDirs + known).firstOrNull { it.exists() && it.isFile }
    }

    private fun shellQuoteSingle(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"

    internal fun buildTermuxChrootOuterScript(
        command: String,
        env: Map<String, String>,
        stdin: String?,
        settings: BorerSettings
    ): String {
        val safeDistro = sanitizeDistro(settings.prootDistro)
        val customRootfs = settings.prootRootfsPath.trim()
        val customSu = settings.suBinaryPath.trim()
        val mmFlag = if (settings.suMountMaster) "-mm" else ""

        val fullCmd = buildString {
            appendLine("export HOME=/root")
            appendLine("export TERM=dumb")
            appendLine("export LANG=C.UTF-8")
            appendLine("export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            appendLine("cd /root 2>/dev/null || cd / 2>/dev/null || true")
            env.forEach { (k, v) ->
                val safeKey = k.replace(Regex("[^A-Za-z0-9_]"), "")
                if (safeKey.isNotEmpty()) {
                    appendLine("export $safeKey=${shellQuoteSingle(v)}")
                }
            }
            appendLine(command)
        }

        val cmdB64 = java.util.Base64.getEncoder().encodeToString(fullCmd.toByteArray(Charsets.UTF_8))
        val stdinB64 = stdin?.let { java.util.Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8)) }

        val rootScript = buildString {
            appendLine("#!/system/bin/sh")
            appendLine("ROOTFS=\"\$1\"")
            appendLine("CMD_SRC=\"\$2\"")
            appendLine("IN_SRC=\"\$3\"")
            appendLine("DISTRO=\"\${4:-$safeDistro}\"")
            appendLine("if [ -z \"\$ROOTFS\" ]; then")
            appendLine("  for D in \\")
            appendLine("    \"/data/local/chroot/\$DISTRO\" \\")
            appendLine("    \"/data/local/\$DISTRO\" \\")
            appendLine("    \"/data/local/tmp/\$DISTRO\" \\")
            appendLine("    \"/data/data/com.termux/files/home/\$DISTRO\" \\")
            appendLine("    \"/data/data/com.termux/files/home/chroot/\$DISTRO\" \\")
            appendLine("    \"/data/data/com.termux/files/usr/var/lib/proot-distro/installed-rootfs/\$DISTRO\" \\")
            appendLine("    \"/data/local/nhsystem/\$DISTRO\" \\")
            appendLine("    \"/data/local/nhsystem/kali-arm64\" \\")
            appendLine("    \"/data/local/chroot\"; do")
            appendLine("    if [ -x \"\$D/bin/sh\" ] || [ -x \"\$D/bin/bash\" ] || [ -x \"\$D/usr/bin/bash\" ] || [ -L \"\$D/bin/sh\" ]; then")
            appendLine("      ROOTFS=\"\$D\"; break")
            appendLine("    fi")
            appendLine("  done")
            appendLine("fi")
            appendLine("if [ -z \"\$ROOTFS\" ] || [ ! -d \"\$ROOTFS\" ]; then")
            appendLine("  echo \"[borer chroot] No chroot rootfs found for '\$DISTRO'\${ROOTFS:+ at \$ROOTFS}. Set Chroot rootfs path or tap Install in Settings -> Runtime.\" >&2")
            appendLine("  exit 127")
            appendLine("fi")
            appendLine("ROOTFS=\$(cd \"\$ROOTFS\" 2>/dev/null && pwd -P || printf '%s' \"\$ROOTFS\")")
            appendLine("ROOTFS=\"\${ROOTFS%/}\"")
            appendLine("CHROOT_BIN=\"\"")
            appendLine("for C in /system/bin/chroot /system/xbin/chroot /sbin/chroot chroot /data/data/com.termux/files/usr/bin/chroot /data/data/com.termux/files/usr/bin/applets/chroot; do")
            appendLine("  case \"\$C\" in")
            appendLine("    /*) if [ -x \"\$C\" ]; then CHROOT_BIN=\"\$C\"; break; fi ;;")
            appendLine("    *) if command -v \"\$C\" >/dev/null 2>&1; then CHROOT_BIN=\$(command -v \"\$C\"); break; fi ;;")
            appendLine("  esac")
            appendLine("done")
            appendLine("USE_BB=0")
            appendLine("if [ -z \"\$CHROOT_BIN\" ]; then")
            appendLine("  for B in /system/bin/busybox /system/xbin/busybox /data/adb/magisk/busybox /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox busybox /data/data/com.termux/files/usr/bin/busybox; do")
            appendLine("    case \"\$B\" in")
            appendLine("      /*) if [ -x \"\$B\" ]; then CHROOT_BIN=\"\$B\"; USE_BB=1; break; fi ;;")
            appendLine("      *) if command -v \"\$B\" >/dev/null 2>&1; then CHROOT_BIN=\$(command -v \"\$B\"); USE_BB=1; break; fi ;;")
            appendLine("    esac")
            appendLine("  done")
            appendLine("fi")
            appendLine("if [ -z \"\$CHROOT_BIN\" ]; then")
            appendLine("  echo '[borer chroot] Neither chroot nor busybox found in root PATH.' >&2")
            appendLine("  exit 127")
            appendLine("fi")
            appendLine("mkdir -p \"\$ROOTFS/proc\" \"\$ROOTFS/sys\" \"\$ROOTFS/dev\" \"\$ROOTFS/tmp\" \"\$ROOTFS/etc\" \"\$ROOTFS/mnt/sdcard\" 2>/dev/null || true")
            appendLine("chmod 1777 \"\$ROOTFS/tmp\" 2>/dev/null || true")
            appendLine("is_mounted() { grep -qsF \" \$1 \" /proc/mounts; }")
            appendLine("is_mounted \"\$ROOTFS/proc\" || mount -t proc proc \"\$ROOTFS/proc\" 2>/dev/null || true")
            appendLine("is_mounted \"\$ROOTFS/sys\" || mount -t sysfs sysfs \"\$ROOTFS/sys\" 2>/dev/null || true")
            appendLine("is_mounted \"\$ROOTFS/dev\" || mount -o bind /dev \"\$ROOTFS/dev\" 2>/dev/null || mount --bind /dev \"\$ROOTFS/dev\" 2>/dev/null || true")
            appendLine("mkdir -p \"\$ROOTFS/dev/pts\" \"\$ROOTFS/dev/shm\" 2>/dev/null || true")
            appendLine("chmod 1777 \"\$ROOTFS/dev/shm\" 2>/dev/null || true")
            appendLine("is_mounted \"\$ROOTFS/dev/pts\" || mount -t devpts -o gid=5,mode=620 devpts \"\$ROOTFS/dev/pts\" 2>/dev/null || mount -o bind /dev/pts \"\$ROOTFS/dev/pts\" 2>/dev/null || mount --bind /dev/pts \"\$ROOTFS/dev/pts\" 2>/dev/null || true")
            appendLine("is_mounted \"\$ROOTFS/dev/shm\" || mount -t tmpfs -o size=256M tmpfs \"\$ROOTFS/dev/shm\" 2>/dev/null || true")
            appendLine("if [ -d /sdcard ]; then is_mounted \"\$ROOTFS/mnt/sdcard\" || mount -o bind /sdcard \"\$ROOTFS/mnt/sdcard\" 2>/dev/null || mount --bind /sdcard \"\$ROOTFS/mnt/sdcard\" 2>/dev/null || true; fi")
            appendLine("if [ -L \"\$ROOTFS/etc/resolv.conf\" ] && [ ! -e \"\$ROOTFS/etc/resolv.conf\" ]; then rm -f \"\$ROOTFS/etc/resolv.conf\" 2>/dev/null || true; fi")
            appendLine("if [ ! -s \"\$ROOTFS/etc/resolv.conf\" ] || ! grep -q 'nameserver' \"\$ROOTFS/etc/resolv.conf\" 2>/dev/null; then printf 'nameserver 8.8.8.8\\nnameserver 1.1.1.1\\n' > \"\$ROOTFS/etc/resolv.conf\" 2>/dev/null || true; fi")
            appendLine("if [ ! -s \"\$ROOTFS/etc/hosts\" ]; then printf '127.0.0.1 localhost\\n::1 localhost\\n' > \"\$ROOTFS/etc/hosts\" 2>/dev/null || true; fi")
            appendLine("CMD_IN=\"/tmp/.borer_cmd_\$\$.sh\"")
            appendLine("CMD_HOST=\"\$ROOTFS\$CMD_IN\"")
            appendLine("IN_HOST=\"\"")
            appendLine("cleanup() { rm -f \"\$CMD_HOST\" \${IN_HOST:+\"\$IN_HOST\"} 2>/dev/null || true; }")
            appendLine("trap cleanup INT TERM")
            appendLine("cat \"\$CMD_SRC\" > \"\$CMD_HOST\" || { echo '[borer chroot] Failed to write command into chroot /tmp' >&2; exit 1; }")
            appendLine("chmod 700 \"\$CMD_HOST\" 2>/dev/null || true")
            appendLine("if [ -n \"\$IN_SRC\" ] && [ -f \"\$IN_SRC\" ]; then")
            appendLine("  IN_HOST=\"\$ROOTFS/tmp/.borer_in_\$\$.dat\"")
            appendLine("  cat \"\$IN_SRC\" > \"\$IN_HOST\"")
            appendLine("fi")
            appendLine("ENV_BIN=\"\"")
            appendLine("if [ -x \"\$ROOTFS/usr/bin/env\" ] || [ -L \"\$ROOTFS/usr/bin/env\" ]; then ENV_BIN=/usr/bin/env; elif [ -x \"\$ROOTFS/bin/env\" ] || [ -L \"\$ROOTFS/bin/env\" ]; then ENV_BIN=/bin/env; fi")
            appendLine("CHROOT_SH=/bin/sh")
            appendLine("if [ -x \"\$ROOTFS/bin/bash\" ] || [ -L \"\$ROOTFS/bin/bash\" ]; then CHROOT_SH=/bin/bash; elif [ -x \"\$ROOTFS/usr/bin/bash\" ] || [ -L \"\$ROOTFS/usr/bin/bash\" ]; then CHROOT_SH=/usr/bin/bash; fi")
            appendLine("unset LD_PRELOAD TMPDIR PREFIX")
            appendLine("case \"\$CHROOT_BIN\" in /data/data/com.termux/*) ;; *) unset LD_LIBRARY_PATH ;; esac")
            appendLine("run_chroot() {")
            appendLine("  if [ \"\$USE_BB\" = \"1\" ]; then")
            appendLine("    if [ -n \"\$ENV_BIN\" ]; then")
            appendLine("      \"\$CHROOT_BIN\" chroot \"\$ROOTFS\" \"\$ENV_BIN\" -i HOME=/root TERM=dumb PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \"\$CHROOT_SH\" \"\$CMD_IN\"")
            appendLine("    else")
            appendLine("      unset LD_LIBRARY_PATH")
            appendLine("      \"\$CHROOT_BIN\" chroot \"\$ROOTFS\" \"\$CHROOT_SH\" \"\$CMD_IN\"")
            appendLine("    fi")
            appendLine("  else")
            appendLine("    if [ -n \"\$ENV_BIN\" ]; then")
            appendLine("      \"\$CHROOT_BIN\" \"\$ROOTFS\" \"\$ENV_BIN\" -i HOME=/root TERM=dumb PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \"\$CHROOT_SH\" \"\$CMD_IN\"")
            appendLine("    else")
            appendLine("      unset LD_LIBRARY_PATH")
            appendLine("      \"\$CHROOT_BIN\" \"\$ROOTFS\" \"\$CHROOT_SH\" \"\$CMD_IN\"")
            appendLine("    fi")
            appendLine("  fi")
            appendLine("}")
            appendLine("if [ -n \"\$IN_HOST\" ] && [ -f \"\$IN_HOST\" ]; then")
            appendLine("  run_chroot < \"\$IN_HOST\"")
            appendLine("else")
            appendLine("  run_chroot")
            appendLine("fi")
            appendLine("RC=\$?")
            appendLine("cleanup")
            appendLine("exit \$RC")
        }
        val rootB64 = java.util.Base64.getEncoder().encodeToString(rootScript.toByteArray(Charsets.UTF_8))

        return buildString {
            append("TMP_BASE=\"\${TMPDIR:-/data/data/com.termux/files/usr/tmp}\"; ")
            append("mkdir -p \"\$TMP_BASE\" 2>/dev/null || true; ")
            append("if [ ! -d \"\$TMP_BASE\" ] || [ ! -w \"\$TMP_BASE\" ]; then TMP_BASE=\"\$HOME\"; fi; ")
            append("WRAP=\$(mktemp \"\$TMP_BASE/.borer_su_XXXXXX.sh\"); ")
            append("CMD_SRC=\$(mktemp \"\$TMP_BASE/.borer_cmd_XXXXXX.sh\"); ")
            if (stdinB64 != null) {
                append("IN_SRC=\$(mktemp \"\$TMP_BASE/.borer_in_XXXXXX.dat\"); ")
            } else {
                append("IN_SRC=''; ")
            }
            append("trap 'rm -f \"\$WRAP\" \"\$CMD_SRC\" \${IN_SRC:+\"\$IN_SRC\"}' EXIT INT TERM; ")
            append("printf '%s' '$rootB64' | base64 -d > \"\$WRAP\"; ")
            append("printf '%s' '$cmdB64' | base64 -d > \"\$CMD_SRC\"; ")
            if (stdinB64 != null) {
                append("printf '%s' '$stdinB64' | base64 -d > \"\$IN_SRC\"; ")
            }
            append("chmod 700 \"\$WRAP\" \"\$CMD_SRC\" 2>/dev/null || true; ")
            if (customSu.isNotBlank()) {
                append("SU_BIN=${shellQuoteSingle(customSu)}; ")
            } else {
                append("SU_BIN=\$(ls /system/bin/su /system/xbin/su /sbin/su /debug_ramdisk/su /su/bin/su /data/adb/ksu/bin/su /data/adb/ap/bin/su 2>/dev/null | head -n1); ")
                append("if [ -z \"\$SU_BIN\" ]; then SU_BIN=\$(command -v su 2>/dev/null || echo su); fi; ")
            }
            append("ROOTFS=${shellQuoteSingle(customRootfs)}; ")
            append("DISTRO=${shellQuoteSingle(safeDistro)}; ")
            append("q() { printf \"'\"; printf '%s' \"\$1\" | sed \"s/'/'\\\"'\\\"'/g\"; printf \"'\"; }; ")
            append("HOST_SH=/system/bin/sh; if [ ! -x \"\$HOST_SH\" ]; then HOST_SH=/bin/sh; fi; ")
            append("SU_CMD=\"\$HOST_SH \$(q \"\$WRAP\") \$(q \"\$ROOTFS\") \$(q \"\$CMD_SRC\") \$(q \"\$IN_SRC\") \$(q \"\$DISTRO\")\"; ")
            append("unset LD_PRELOAD LD_LIBRARY_PATH; ")
            append("\"\$SU_BIN\" $mmFlag -c \"\$SU_CMD\"")
        }
    }

    private suspend fun execTermuxChroot(
        context: Context,
        command: String,
        env: Map<String, String>,
        timeoutMs: Long,
        stdin: String?,
        settings: BorerSettings
    ): ShellExecResult = withContext(Dispatchers.IO) {
        if (!isPackageInstalled(context, TERMUX_PACKAGE)) {
            return@withContext ShellExecResult(
                exitCode = null,
                output = "[termux error] com.termux is not installed. Install Termux + Linux chroot rootfs or switch Shell Backend in Settings -> Runtime."
            )
        }
        if (ContextCompat.checkSelfPermission(context, TERMUX_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            return@withContext ShellExecResult(
                exitCode = null,
                output = "[termux error] Missing permission com.termux.permission.RUN_COMMAND. Grant it in Settings -> Runtime."
            )
        }

        val outerScript = buildTermuxChrootOuterScript(command, env, stdin, settings)

        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<TermuxCommandResult>()
        pendingResults[requestId] = deferred

        try {
            val cbIntent = Intent(context, TermuxResultReceiver::class.java).apply {
                setPackage(context.packageName)
                data = Uri.parse("borer://termux-result/$requestId")
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_ONE_SHOT
            }
            val pendingIntent = runCatching {
                PendingIntent.getBroadcast(
                    context,
                    requestId.hashCode().absoluteValue,
                    cbIntent,
                    flags
                )
            }.getOrElse {
                PendingIntent.getBroadcast(
                    context,
                    requestId.hashCode().absoluteValue,
                    cbIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                )
            }

            val launchIntent = Intent().apply {
                setClassName(TERMUX_PACKAGE, TERMUX_SERVICE)
                action = TERMUX_ACTION
                putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", outerScript))
                putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_HOME)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
            }

            try {
                ContextCompat.startForegroundService(context, launchIntent)
            } catch (t: Throwable) {
                pendingResults.remove(requestId)
                return@withContext ShellExecResult(
                    exitCode = null,
                    output = "[termux dispatch error] ${t.message}. Ensure Termux is installed and allow-external-apps=true is set in ~/.termux/termux.properties."
                )
            }

            val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
            if (result == null) {
                ShellExecResult(exitCode = null, output = "[timeout waiting for Termux chroot response after ${timeoutMs}ms]", timedOut = true)
            } else {
                val combined = buildString {
                    if (result.stdout.isNotBlank()) append(result.stdout)
                    if (result.stderr.isNotBlank()) {
                        if (isNotEmpty() && !endsWith("\n")) append('\n')
                        append(result.stderr)
                    }
                    if (!result.errMsg.isNullOrBlank()) {
                        if (isNotEmpty() && !endsWith("\n")) append('\n')
                        append("[termux] ${result.errMsg}")
                    }
                }
                ShellExecResult(exitCode = result.exitCode, output = combined, timedOut = false)
            }
        } finally {
            pendingResults.remove(requestId)
        }
    }

    private fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        }.getOrDefault(false)
    }

    private fun resolveAndroidShell(): String =
        if (File("/system/bin/sh").exists()) "/system/bin/sh" else "/bin/sh"

    private fun sanitizeDistro(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9._-]"), "").ifBlank { "ubuntu" }
}
