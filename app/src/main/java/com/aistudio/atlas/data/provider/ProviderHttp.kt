package com.aistudio.atlas.data.provider

import com.aistudio.atlas.domain.agent.ProviderException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object ProviderHttp {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .callTimeout(240, TimeUnit.SECONDS)
        .build()

    fun executeText(label: String, request: Request): String {
        return try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw ProviderException("$label HTTP ${response.code}: ${body.take(1200).ifBlank { "(empty body)" }}")
                }
                body
            }
        } catch (e: ProviderException) {
            throw e
        } catch (e: Exception) {
            throw ProviderException("$label request failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    fun openStream(label: String, request: Request): okhttp3.Response {
        val response = try {
            client.newCall(request).execute()
        } catch (e: Exception) {
            throw ProviderException("$label stream request failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
        if (!response.isSuccessful) {
            val body = response.body?.string().orEmpty()
            response.close()
            throw ProviderException("$label HTTP ${response.code}: ${body.take(1200).ifBlank { "(empty body)" }}")
        }
        return response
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