package com.aistudio.atlas.data.search

import com.aistudio.atlas.data.mcp.McpException
import com.aistudio.atlas.data.mcp.McpStdioClient
import com.aistudio.atlas.domain.tools.SearchService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class SearchHit(val title: String, val url: String, val snippet: String)

class WebSearchService(
    private val tinyFishKeyProvider: () -> String,
    private val whsearchCommandProvider: () -> String = { "" },
    private val mcpClient: McpStdioClient? = null
) : SearchService {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    override suspend fun search(query: String, limit: Int): String = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()
        tinyFish(query, limit).onSuccess { hits ->
            if (hits.isNotEmpty()) return@withContext formatHits("TinyFish", hits)
        }.onFailure { errors += "TinyFish: ${it.message}" }
        whSearch(query, limit).onSuccess { text ->
            if (text.isNotBlank()) return@withContext formatRaw("whsearch (MCP)", text)
        }.onFailure { errors += "whsearch: ${it.message}" }
        duckDuckGo(query, limit).onSuccess { hits ->
            if (hits.isNotEmpty()) return@withContext formatHits("DuckDuckGo", hits)
        }.onFailure { errors += "DuckDuckGo: ${it.message}" }
        val body = "error: web search failed. " + errors.joinToString("; ").ifBlank { "no results" }
        body
    }

    override suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (!isHttpUrl(cleanUrl)) return@withContext "error: fetch needs an http(s) URL, got: $cleanUrl"
        jinaFetch(cleanUrl).onSuccess { text ->
            if (text.isNotBlank()) return@withContext text.take(MAX_FETCH_CHARS)
        }
        directFetch(cleanUrl).fold(
            onSuccess = { it.take(MAX_FETCH_CHARS) },
            onFailure = { "error: fetch failed for $cleanUrl: ${it.message}" }
        )
    }

    override suspend fun http(method: String, url: String, headers: Map<String, String>, body: String?): String =
        withContext(Dispatchers.IO) {
            if (!isHttpUrl(url)) return@withContext "error: http needs an http(s) URL, got: $url"
            val verb = method.uppercase().ifBlank { "GET" }
            if (verb !in setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")) {
                return@withContext "error: unsupported HTTP method: $verb"
            }
            try {
                val builder = Request.Builder().url(url)
                headers.forEach { (k, v) -> if (k.isNotBlank()) builder.header(k.trim(), v) }
                val media = (headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value)
                    ?.toMediaTypeOrNull() ?: "application/octet-stream".toMediaTypeOrNull()
                val requestBody = body?.toRequestBody(media)
                when (verb) {
                    "GET" -> builder.get()
                    "HEAD" -> builder.head()
                    "DELETE" -> builder.delete(requestBody)
                    else -> builder.method(verb, requestBody ?: "".toRequestBody(media))
                }
                client.newCall(builder.build()).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    buildString {
                        appendLine("HTTP ${response.code} ${response.message} for $verb $url")
                        append(text.take(MAX_FETCH_CHARS))
                        if (text.length > MAX_FETCH_CHARS) appendLine("\n[body truncated]")
                    }
                }
            } catch (e: Exception) {
                "error: http request failed: ${e.message ?: e::class.simpleName}"
            }
        }

    private suspend fun whSearch(query: String, limit: Int): Result<String> {
        if (whsearchCommandProvider().isBlank()) {
            return Result.failure(IllegalStateException("not configured (Settings > whsearch command)"))
        }
        val client = mcpClient ?: return Result.failure(IllegalStateException("MCP client unavailable"))
        return try {
            Result.success(client.search(query, limit))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: McpException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun formatRaw(provider: String, text: String): String =
        "Search results via " + provider + ":\n" + text.take(MAX_FETCH_CHARS) + "\nCite the URLs/titles above when you use these findings."

    private fun formatHits(provider: String, hits: List<SearchHit>): String = buildString {
        appendLine("Search results via $provider (${hits.size}):")
        hits.forEachIndexed { index, hit ->
            appendLine("${index + 1}. ${hit.title}")
            appendLine("   ${hit.url}")
            if (hit.snippet.isNotBlank()) appendLine("   ${hit.snippet.take(400)}")
        }
        appendLine("Cite result numbers/URLs when you use these findings.")
    }

    private fun tinyFish(query: String, limit: Int): Result<List<SearchHit>> {
        val key = tinyFishKeyProvider().trim()
        if (key.isEmpty()) return Result.failure(IllegalStateException("no TinyFish API key configured"))
        val thai = query.any { it.code in 0x0E01..0x0E5B }
        val builder = StringBuilder("https://api.search.tinyfish.ai?query=")
            .append(URLEncoder.encode(query, "UTF-8"))
            .append("&page=0")
        if (thai) builder.append("&language=th&location=TH")
        val request = Request.Builder()
            .url(builder.toString())
            .header("X-API-Key", key)
            .header("Accept", "application/json")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    Result.failure(IllegalStateException("HTTP ${response.code}"))
                } else {
                    Result.success(parseTinyFish(text).take(limit.coerceIn(1, 20)))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun duckDuckGo(query: String, limit: Int): Result<List<SearchHit>> {
        val url = "https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(query, "UTF-8")
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Android) Atlas/0.1")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    Result.failure(IllegalStateException("HTTP ${response.code}"))
                } else {
                    Result.success(parseDdg(text).take(limit.coerceIn(1, 20)))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun jinaFetch(url: String): Result<String> {
        val request = Request.Builder()
            .url("https://r.jina.ai/" + url)
            .header("Accept", "text/plain")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (response.isSuccessful && text.isNotBlank() && !text.startsWith("error:")) {
                    Result.success(text)
                } else {
                    Result.failure(IllegalStateException("Jina HTTP ${response.code}"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun directFetch(url: String): Result<String> {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Android) Atlas/0.1")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    Result.failure(IllegalStateException("HTTP ${response.code} ${response.message}"))
                } else {
                    Result.success(stripHtml(text))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        private const val MAX_FETCH_CHARS = 60_000
        private val json = Json { ignoreUnknownKeys = true }

        fun isHttpUrl(url: String): Boolean {
            val clean = url.trim().lowercase()
            return clean.startsWith("http://") || clean.startsWith("https://")
        }

        fun parseTinyFish(body: String): List<SearchHit> {
            return try {
                val root = json.parseToJsonElement(body).jsonObject
                val results = root["results"]?.jsonArray ?: return emptyList()
                results.mapNotNull { element ->
                    val obj = element.jsonObject
                    val title = obj["title"]?.jsonPrimitive?.content?.trim().orEmpty()
                    val url = obj["url"]?.jsonPrimitive?.content?.trim().orEmpty()
                    if (title.isEmpty() || url.isEmpty()) return@mapNotNull null
                    val snippet = obj["snippet"]?.jsonPrimitive?.content
                        ?: obj["description"]?.jsonPrimitive?.content.orEmpty()
                    SearchHit(title, url, snippet.trim())
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        fun parseDdg(html: String): List<SearchHit> {
            val anchorRegex = Regex("""<a[^>]+class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
            val snippetRegex = Regex("""class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
            val snippets = snippetRegex.findAll(html).map { stripHtml(it.groupValues[1]).replace(Regex("\\s+"), " ").trim() }.toList()
            return anchorRegex.findAll(html).mapIndexedNotNull { index, match ->
                val rawHref = match.groupValues[1]
                val url = decodeDdgHref(rawHref)
                val title = stripHtml(match.groupValues[2]).replace(Regex("\\s+"), " ").trim()
                if (url.isEmpty() || title.isEmpty()) null else SearchHit(title, url, snippets.getOrNull(index).orEmpty())
            }.toList()
        }

        private fun decodeDdgHref(href: String): String {
            val clean = href.replace("&amp;", "&")
            val uddg = Regex("""[?&]uddg=([^&]+)""").find(clean)?.groupValues?.get(1)
            val decoded = if (uddg != null) {
                try { URLDecoder.decode(uddg, "UTF-8") } catch (_: Exception) { uddg }
            } else if (clean.startsWith("//")) {
                "https:$clean"
            } else {
                clean
            }
            return decoded.trim()
        }

        fun stripHtml(html: String): String {
            var text = html
            text = text.replace(Regex("""(?is)<script.*?</script>"""), " ")
            text = text.replace(Regex("""(?is)<style.*?</style>"""), " ")
            text = text.replace(Regex("""(?i)<br\s*/?>"""), "\n")
            text = text.replace(Regex("""(?i)</(p|div|li|tr|h[1-6])>"""), "\n")
            text = text.replace(Regex("<[^>]+>"), " ")
            text = text.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
            text = text.replace(Regex("[ \\t]+"), " ")
            text = text.replace(Regex("\n\\s*\n+"), "\n\n")
            return text.trim()
        }
    }
}