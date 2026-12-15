package com.aistudio.atlas.data.provider

import com.aistudio.atlas.domain.agent.ProviderException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

object ProviderHttp {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .callTimeout(240, TimeUnit.SECONDS)
        .build()

    fun executeText(label: String, requestFactory: () -> Request): String {
        return executeWithRetry(label, requestFactory).use { response ->
            response.body?.string().orEmpty()
        }
    }

    fun openStream(label: String, requestFactory: () -> Request): Response =
        executeWithRetry(label, requestFactory)

    private fun executeWithRetry(label: String, requestFactory: () -> Request): Response {
        var lastError: IOException? = null
        for (attempt in 1..4) {
            try {
                val response = client.newCall(requestFactory()).execute()
                if (response.isSuccessful) return response
                val code = response.code
                val body = response.body?.string().orEmpty()
                response.close()
                if ((code == 429 || code >= 500) && attempt < 4) {
                    Thread.sleep(backoffMs(attempt))
                    continue
                }
                throw ProviderException("$label HTTP $code: ${body.take(1200).ifBlank { "(empty body)" }}")
            } catch (e: ProviderException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == 4) break
                Thread.sleep(backoffMs(attempt))
            }
        }
        throw ProviderException(
            "$label request failed after 4 attempts: ${lastError?.let { it::class.simpleName + ": " + (it.message ?: "unknown error") } ?: "unknown error"} " +
                "(check Wi-Fi/DNS/VPN on this phone, then retry the same prompt)"
        )
    }

    private fun backoffMs(attempt: Int): Long = when (attempt) {
        1 -> 1_000L
        2 -> 3_000L
        else -> 8_000L
    }

    fun sseDataLines(response: okhttp3.Response): Sequence<String> = sequence {
        val source = response.body?.source() ?: return@sequence
        while (true) {
            val line = source.readUtf8Line() ?: break
            if (line.startsWith("data:")) {
                yield(line.removePrefix("data:").trim())
            }
        }
    }

    fun baseUrl(raw: String): String = raw.trim().trimEnd('/')

    fun parseArgsObject(arguments: String): JsonObject {
        val text = arguments.trim()
        if (text.isEmpty() || text == "null") return JsonObject(emptyMap())
        return try {
            json.parseToJsonElement(text).jsonObject
        } catch (_: Exception) {
            JsonObject(emptyMap())
        }
    }

    fun excerpt(text: String, max: Int = 1200): String =
        if (text.length <= max) text else text.take(max) + "…[truncated]"
}