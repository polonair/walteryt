package top.polonair.walteryt

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class YouTubeTest {
    @Test fun paginatedSubscriptionCatalog() {
        val calls = mutableListOf<String>()
        val api = YouTube { path, params ->
            calls.add(path)
            val next = params["pageToken"] == "second"
            JSONObject(when (path) {
                "subscriptions" -> {
                    assertEquals("true", params["mine"])
                    if (!next) """{"nextPageToken":"second","items":[{"snippet":{"resourceId":{"channelId":"one"}}}]}"""
                    else """{"items":[{"snippet":{"resourceId":{"channelId":"two"}}}]}"""
                }
                "channels" -> {
                    assertEquals("one", params["id"])
                    """{"items":[{"contentDetails":{"relatedPlaylists":{"uploads":"uploads"}}}]}"""
                }
                "playlistItems" -> if (!next) """{"nextPageToken":"second","items":[
                    {"contentDetails":{"videoId":"old","videoPublishedAt":"2025-01-01T00:00:00Z"}},
                    {"contentDetails":{"videoId":"short","videoPublishedAt":"2026-01-01T00:00:00Z"}}]}"""
                    else """{"items":[{"contentDetails":{"videoId":"live"}}]}"""
                "videos" -> {
                    assertFalse(params.containsKey("maxResults"))
                    val videos = JSONObject(
                    """{"items":[{"id":"short","snippet":{"title":"Short","channelTitle":"Author","channelId":"one",
                    "publishedAt":"2026-01-01T00:00:00Z"},"contentDetails":{"duration":"PT30S"}},
                    {"id":"live","snippet":{"title":"Live","channelTitle":"Author","channelId":"one",
                    "publishedAt":"2026-01-02T00:00:00Z","liveBroadcastContent":"upcoming"},"contentDetails":{"duration":"P0D"}}]}""").getJSONArray("items")
                    val video = videos.getJSONObject(if (params["id"] == "short") 0 else 1)
                    """{"items":[$video]}"""
                }
                else -> error(path)
            })
        }
        val channels = api.subscriptions()
        assertEquals(setOf("one", "two"), channels)
        val policy = ScanPolicy(LocalDate.parse("2026-01-01"), ZoneOffset.UTC, setOf("two"))
        val user = Account("me")
        val rows = reconcile(user, emptyList(), api.scan(user, channels, policy, emptyList()).flatMap { it.events }.toList(), policy)
        assertEquals(30000L, rows.first().durationMs)
        assertEquals(Availability.WAITING, rows.last().availability)
        assertEquals(7, calls.size)
    }

    @Test fun rejectRepeatedCursor() {
        val api = YouTube { _, _ -> JSONObject("""{"items":[],"nextPageToken":"same"}""") }
        assertThrows(java.io.IOException::class.java) { api.subscriptions() }
    }

    @Test fun showFirstResultBeforeFinishing122Channels() {
        var requests = 0
        val api = YouTube { path, params ->
            when (path) {
                "channels" -> {
                    val items = params.getValue("id").split(",").joinToString(",") {
                        if (it == "3") "{}" else """{"contentDetails":{"relatedPlaylists":{"uploads":"$it"}}}"""
                    }
                    JSONObject("""{"items":[$items]}""")
                }
                "playlistItems" -> {
                    requests++
                    when (params["playlistId"]) {
                        "1" -> throw ApiFailure(404, "playlistNotFound")
                        "2" -> throw java.net.SocketTimeoutException()
                        "0" -> JSONObject("""{"items":[{"contentDetails":{"videoId":"video"}}]}""")
                        else -> JSONObject("""{"items":[]}""")
                    }
                }
                "videos" -> JSONObject("""{"items":[{"id":"video","snippet":{"title":"First","channelId":"0",
                    "publishedAt":"2026-01-01T00:00:00Z"},"contentDetails":{"duration":"PT2M"}}]}""")
                else -> error(path)
            }
        }
        val scan = api.scan(Account("me"), (0..121).map { it.toString() }.toSet(), ScanPolicy(), emptyList()).iterator()
        assertEquals(1, scan.next().events.size)
        assertEquals(1, requests)
        val last = scan.asSequence().last()
        assertEquals(122, last.checked)
        assertEquals(3, last.skipped)
    }

    @Test fun scheduleOptions() {
        assertEquals(listOf(15, 30, 60, 180, 360, 720, 1440), intervals)
    }
}
