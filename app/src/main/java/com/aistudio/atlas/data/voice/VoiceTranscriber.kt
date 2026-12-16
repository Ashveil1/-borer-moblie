package com.aistudio.atlas.data.voice

import com.aistudio.atlas.data.shell.RootShell
import java.io.File

class VoiceTranscriber(
    private val localWhisper: LocalWhisper,
    private val shell: RootShell,
    private val debugLog: (String) -> Unit = {}
) {
    suspend fun transcribe(wavFile: File, pcm: ShortArray, language: String): String {
        val localStarted = System.currentTimeMillis()
        val localText = try {
            localWhisper.transcribe(pcm, language)
        } catch (t: Throwable) {
            debugLog("voice local whisper threw: " + t.javaClass.simpleName + ": " + t.message)
            null
        }
        if (localText != null) {
            val elapsed = System.currentTimeMillis() - localStarted
            debugLog(
                "voice transcribe exit=0 chars=" + localText.length + " lang=" + language + " mode=local-whisper" +
                    " audioMs=" + (pcm.size * 1000L / 16000) + " ms=" + elapsed +
                    " out=" + localText.take(120).replace("\n", " ")
            )
            return localText
        }
        return transcribeViaRoot(wavFile, language)
    }

    private suspend fun transcribeViaRoot(wavFile: File, language: String): String {
        val started = System.currentTimeMillis()
        val command = "rm -f /root/atlas-turn.txt; " +
            "cp " + RootShell.shellQuote(wavFile.absolutePath) + " /root/atlas-turn.wav && " +
            "/usr/local/bin/whisper-cli -m /root/models/ggml-base.bin -f /root/atlas-turn.wav -l " + language +
            " -otxt -of /root/atlas-turn -nt -np -t 6 -bs 1 >/dev/null 2>&1; " +
            "cat /root/atlas-turn.txt 2>/dev/null"
        val result = shell.exec(command, "", 240)
        val text = result.output.trim()
        val elapsed = System.currentTimeMillis() - started
        debugLog(
            "voice transcribe exit=" + result.exitCode + " chars=" + text.length +
                " mode=" + result.mode + " ms=" + elapsed + " out=" + text.take(120).replace("\n", " ")
        )
        return text
    }
}
