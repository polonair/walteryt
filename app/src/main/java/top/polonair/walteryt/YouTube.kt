package top.polonair.walteryt

import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

class ApiFailure(val status: Int, val reason: String, val until: Long = 0) : IOException()

internal fun youtubeRequest(token: String, path: String, params: Map<String, String>, endpoint: CatalogEndpoint): JSONObject {
    val query = params.entries.joinToString("&") { it.key + "=" + URLEncoder.encode(it.value, "UTF-8") }
    return endpoint.read { host -> readCatalog(token, URL("https://$host/youtube/v3/$path?$query")) }
}

private fun readCatalog(token: String, url: URL): JSONObject {
    val conn = url.openConnection() as HttpsURLConnection
    try {
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("Authorization", "Bearer $token")
        val code = conn.responseCode
        if (code != 200) {
            val reason = runCatching {
                JSONObject(conn.errorStream.bufferedReader().use { it.readText() })
                    .getJSONObject("error").getJSONArray("errors").getJSONObject(0).getString("reason")
            }.getOrDefault("")
            throw ApiFailure(code, reason, retryAfter(conn.getHeaderField("Retry-After"), System.currentTimeMillis()))
        }
        return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
    } finally { conn.disconnect() }
}

class YouTube(private val request: (String, Map<String, String>) -> JSONObject) {
    private fun pages(path: String, vararg params: Pair<String, String>) = sequence {
        val args = if (path == "videos") mapOf(*params) else mapOf(*params) + ("maxResults" to "50")
        val seen = mutableSetOf<String>()
        var cursor = ""
        do {
            if (!seen.add(cursor)) throw IOException("Repeated page")
            val response = request(path, if (cursor.isEmpty()) args else args + ("pageToken" to cursor))
            val items = response.optJSONArray("items") ?: org.json.JSONArray()
            yield(List(items.length()) { items.getJSONObject(it) })
            cursor = response.optString("nextPageToken")
        } while (cursor.isNotEmpty())
    }

    fun owner(): Pair<Account, String> {
        val row = pages("channels", "mine" to "true", "part" to "snippet").flatten().firstOrNull()
            ?: throw ApiFailure(404, "noChannel")
        return Account(row.getString("id")) to row.getJSONObject("snippet").getString("title")
    }

    fun subscriptions() = pages("subscriptions", "mine" to "true", "part" to "snippet")
        .flatten().map { it.getJSONObject("snippet").getJSONObject("resourceId").getString("channelId") }.toSet()

    data class Progress(val checked: Int, val skipped: Int, val events: List<CatalogEvent>)

    fun scan(account: Account, channels: Set<String>, policy: ScanPolicy, waiting: List<String>) = sequence {
        val cutoff = policy.since.atStartOfDay(policy.zone).toInstant()
        val pending = linkedSetOf<String>()
        val seen = mutableSetOf<String>()
        var checked = 0
        var skipped = 0
        var first = true

        suspend fun SequenceScope<Progress>.flush() {
            for (batch in pending.toList().chunked(50)) {
                val events = videos(account, batch)
                if (events.isNotEmpty()) first = false
                yield(Progress(checked, skipped, events))
            }
            pending.clear()
        }

        for (batch in (channels - policy.excludedChannels).chunked(50)) {
            val lists = pages("channels", "part" to "contentDetails", "id" to batch.joinToString(","))
                .flatten().mapNotNull { it.optJSONObject("contentDetails")?.optJSONObject("relatedPlaylists")
                    ?.optString("uploads")?.takeIf(String::isNotBlank) }.toList()
            skipped += batch.size - lists.size
            checked += batch.size - lists.size
            for (list in lists) {
                try {
                    for (page in pages("playlistItems", "part" to "contentDetails", "playlistId" to list)) {
                        var oldPage = page.isNotEmpty()
                        for (row in page) {
                            val details = row.optJSONObject("contentDetails") ?: continue
                            val id = details.optString("videoId").takeIf(String::isNotBlank) ?: continue
                            val date = details.optString("videoPublishedAt")
                            if (date.isBlank() || !Instant.parse(date).isBefore(cutoff)) {
                                oldPage = false
                                if (seen.add(id)) pending.add(id)
                            }
                        }
                        if (oldPage) break
                        if (first || pending.size >= 50) flush()
                    }
                } catch (e: ApiFailure) {
                    if (e.reason !in setOf("playlistNotFound", "playlistItemsNotAccessible", "playlistForbidden")) throw e
                    skipped++
                } catch (_: java.net.SocketTimeoutException) {
                    skipped++
                }
                checked++
                if (checked % 10 == 0) flush()
                yield(Progress(checked, skipped, emptyList()))
            }
            flush()
            yield(Progress(checked, skipped, emptyList()))
        }
        pending.addAll(waiting.filter { seen.add(it) })
        flush()
    }

    private fun videos(account: Account, batch: List<String>): List<CatalogEvent> =
        pages("videos", "part" to "snippet,contentDetails", "id" to batch.joinToString(","))
            .flatten().mapNotNull { row ->
                val info = row.optJSONObject("snippet") ?: return@mapNotNull null
                val raw = row.optJSONObject("contentDetails")?.optString("duration").orEmpty()
                val duration = if (raw.isBlank()) 0L else Duration.parse(raw).toMillis()
                val live = info.optString("liveBroadcastContent") in setOf("live", "upcoming") || duration == 0L
                CatalogEvent.Published(info.getString("channelId"), Episode(account.id, row.getString("id"),
                    info.getString("title"), info.optString("channelTitle"), Instant.parse(info.getString("publishedAt")).toEpochMilli(),
                    duration, availability = if (live) Availability.WAITING else Availability.AVAILABLE))
            }.toList()
}
