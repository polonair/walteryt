package top.polonair.walteryt

import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

class ApiFailure(val status: Int, val reason: String) : IOException()

fun youtubeRequest(token: String, path: String, params: Map<String, String>): JSONObject {
    val query = params.entries.joinToString("&") { it.key + "=" + URLEncoder.encode(it.value, "UTF-8") }
    val conn = URL("https://www.googleapis.com/youtube/v3/$path?$query").openConnection() as HttpsURLConnection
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
            throw ApiFailure(code, reason)
        }
        return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
    } finally { conn.disconnect() }
}

class YouTube(private val request: (String, Map<String, String>) -> JSONObject) {
    private fun pages(path: String, vararg params: Pair<String, String>) = sequence {
        val args = mapOf(*params) + ("maxResults" to "50")
        val seen = mutableSetOf<String>()
        var cursor = ""
        do {
            if (!seen.add(cursor)) throw IOException("Repeated page")
            val response = request(path, if (cursor.isEmpty()) args else args + ("pageToken" to cursor))
            val items = response.getJSONArray("items")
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

    fun catalog(account: Account, channels: Set<String>, policy: ScanPolicy, waiting: List<String>): List<CatalogEvent> {
        val cutoff = policy.since.atStartOfDay(policy.zone).toInstant()
        val ids = waiting.toMutableSet()
        for (batch in (channels - policy.excludedChannels).chunked(50)) {
            val lists = pages("channels", "part" to "contentDetails", "id" to batch.joinToString(","))
                .flatten().map { it.getJSONObject("contentDetails").getJSONObject("relatedPlaylists").getString("uploads") }
            for (list in lists) {
                try {
                    for (page in pages("playlistItems", "part" to "contentDetails", "playlistId" to list)) {
                        var oldPage = page.isNotEmpty()
                        for (row in page) {
                            val details = row.getJSONObject("contentDetails")
                            val date = details.optString("videoPublishedAt")
                            if (date.isBlank() || !Instant.parse(date).isBefore(cutoff)) {
                                oldPage = false
                                ids.add(details.getString("videoId"))
                            }
                        }
                        // An entire old uploads page is a quota-saving heuristic, not a deletion signal.
                        if (oldPage) break
                    }
                } catch (e: ApiFailure) {
                    if (e.reason !in setOf("playlistNotFound", "playlistItemsNotAccessible")) throw e
                }
            }
        }
        return ids.chunked(50).flatMap { batch ->
            pages("videos", "part" to "snippet,contentDetails", "id" to batch.joinToString(","))
                .flatten().map { row ->
                    val info = row.getJSONObject("snippet")
                    val duration = Duration.parse(row.getJSONObject("contentDetails").getString("duration")).toMillis()
                    val live = info.optString("liveBroadcastContent") in setOf("live", "upcoming") || duration == 0L
                    CatalogEvent.Published(info.getString("channelId"), Episode(account.id, row.getString("id"),
                        info.getString("title"), info.getString("channelTitle"), Instant.parse(info.getString("publishedAt")).toEpochMilli(),
                        duration, availability = if (live) Availability.WAITING else Availability.AVAILABLE))
                }.toList()
        }
    }
}
