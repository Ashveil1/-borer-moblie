package com.aistudio.atlas.data.voice

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

data class TtsModelSpec(
    val id: String,
    val title: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
    val requiredEntries: List<String>
)

private val thaiCharRegex = Regex("[\\u0E00-\\u0E7F]")

fun detectTtsLanguage(text: String): String = if (thaiCharRegex.containsMatchIn(text)) "th" else "en"

class TtsModelStore(
    context: Context,
    private val debugLog: (String) -> Unit = {}
) {
    private val rootDir = File(context.filesDir, "voice-tts")
    private val downloadDir = File(context.cacheDir, "voice-tts-download")

    @Synchronized
    fun ensure(language: String, onProgress: (Int) -> Unit = {}): File {
        val spec = specFor(language)
        val targetDir = File(rootDir, spec.id)
        if (isReady(targetDir, spec)) return targetDir
        debugLog("tts model download start lang=" + spec.id)
        onProgress(0)
        if (targetDir.exists()) targetDir.deleteRecursively()
        if (!downloadDir.exists()) downloadDir.mkdirs()
        val archive = File(downloadDir, spec.id + ".tar.bz2")
        try {
            download(spec, archive, onProgress)
            val staging = File(rootDir, spec.id + ".staging")
            if (staging.exists()) staging.deleteRecursively()
            if (!rootDir.exists()) rootDir.mkdirs()
            staging.mkdirs()
            extract(archive, staging)
            if (!isReady(staging, spec)) {
                throw IOException("TTS model archive missing required files: " + spec.id)
            }
            if (!staging.renameTo(targetDir)) {
                throw IOException("TTS model move failed: " + spec.id)
            }
            debugLog("tts model ready lang=" + spec.id)
            return targetDir
        } catch (e: Exception) {
            debugLog("tts model failed lang=" + spec.id + ": " + e.javaClass.simpleName + ": " + e.message)
            throw e
        } finally {
            runCatching { archive.delete() }
        }
    }

    private fun download(spec: TtsModelSpec, dest: File, onProgress: (Int) -> Unit) {
        val usable = rootDir.usableSpace
        if (usable in 1..(spec.sizeBytes + 40L * 1024 * 1024)) {
            throw IOException("Not enough free storage for voice model " + spec.id)
        }
        val connection = (URI(spec.url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Atlas-Android")
            setRequestProperty("Accept", "application/octet-stream")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("HTTP " + code + " downloading voice model")
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: spec.sizeBytes
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        val percent = ((downloaded * 100L) / total.coerceAtLeast(1L)).toInt().coerceIn(0, 99)
                        if (percent >= lastPercent + 2) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                }
            }
            if (downloaded != spec.sizeBytes) {
                throw IOException("voice model size mismatch: got " + downloaded + " expected " + spec.sizeBytes)
            }
            val hash = digest.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
            if (!hash.equals(spec.sha256, ignoreCase = true)) {
                throw IOException("voice model checksum mismatch: " + spec.id)
            }
            onProgress(100)
        } finally {
            connection.disconnect()
        }
    }

    private fun extract(archive: File, targetDir: File) {
        val canonicalRoot = targetDir.canonicalFile
        BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive))).use { bz ->
            TarArchiveInputStream(bz).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    val name = entry.name.replace('\\', '/').trimStart('/')
                    val relative = if (name.contains('/')) name.substringAfter('/') else ""
                    if (relative.isEmpty()) continue
                    val outFile = File(targetDir, relative)
                    val canonicalOut = outFile.canonicalFile
                    if (!canonicalOut.path.startsWith(canonicalRoot.path + File.separator)) {
                        throw IOException("unsafe archive entry: " + entry.name)
                    }
                    if (entry.isDirectory) {
                        canonicalOut.mkdirs()
                    } else {
                        canonicalOut.parentFile?.mkdirs()
                        FileOutputStream(canonicalOut).use { output -> tar.copyTo(output) }
                    }
                }
            }
        }
    }

    private fun isReady(dir: File, spec: TtsModelSpec): Boolean =
        dir.isDirectory && spec.requiredEntries.all { File(dir, it).exists() }

    private fun specFor(language: String): TtsModelSpec = when (language) {
        "th" -> THAI
        else -> ENGLISH
    }

    companion object {
        private const val BASE_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"
        val THAI = TtsModelSpec(
            id = "th",
            title = "Thai",
            url = BASE_URL + "vits-mms-tha.tar.bz2",
            sizeBytes = 107_763_751L,
            sha256 = "e774f69a873806d5be445f107e72c9b3bd828188e1d5002f8ece8886d5528fa5",
            requiredEntries = listOf("model.onnx", "tokens.txt")
        )
        val ENGLISH = TtsModelSpec(
            id = "en",
            title = "English",
            url = BASE_URL + "vits-mms-eng.tar.bz2",
            sizeBytes = 107_737_708L,
            sha256 = "8712cb52f71ee00bde27b8c18058d97a794fccf873c4629fbea0de87d31366b4",
            requiredEntries = listOf("model.onnx", "tokens.txt")
        )
    }
}
