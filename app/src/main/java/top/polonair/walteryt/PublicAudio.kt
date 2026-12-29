package top.polonair.walteryt

import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

class AudioProblem(val explanation: String, val kind: Refusal = Refusal.ITEM, val until: Long = 0) : IOException(explanation)

internal object PublicAudio {
    private const val agent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 Version/26.0 Safari/605.1.15"

    // A public player request is independent of the authenticated Data API client.
    fun resolve(item: Episode): AudioSource {
        val client = JSONObject().put("clientName", "VISIONOS").put("clientVersion", "1.02")
            .put("hl", "en").put("deviceMake", "Apple").put("osName", "visionOS")
        val body = JSONObject().put("videoId", item.videoId)
            .put("context", JSONObject().put("client", client)).toString().toByteArray()
        val conn = URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", agent)
            conn.setRequestProperty("X-YouTube-Client-Name", "101")
            conn.setRequestProperty("X-YouTube-Client-Version", "1.02")
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code != 200) throw httpProblem("Плеер YouTube", code, conn.getHeaderField("Retry-After"))
            return select(item, JSONObject(conn.inputStream.bufferedReader().use { it.readText() }))
        } finally { conn.disconnect() }
    }

    fun select(item: Episode, player: JSONObject): AudioSource {
        val status = player.optJSONObject("playabilityStatus")?.optString("status")
        if (status == "LOGIN_REQUIRED") {
            val reason = player.optJSONObject("playabilityStatus")?.optString("reason").orEmpty()
            if (reason.contains("bot", true) || reason.contains("unusual traffic", true))
                throw AudioProblem("YouTube требует проверки пользователя", Refusal.LIMIT)
            throw AudioProblem("YouTube требует входа для воспроизведения. Подписки доступны отдельно", Refusal.LOGIN)
        }
        if (status != "OK") throw AudioProblem("Плеер YouTube · ${status ?: "нет ответа"}")
        val details = player.optJSONObject("videoDetails")
        if (details?.optString("videoId") != item.videoId || details.optBoolean("isLive") || details.optBoolean("isUpcoming"))
            throw AudioProblem("Запись пока недоступна")
        val formats = player.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")
            ?: throw AudioProblem("Нет отдельных аудиоформатов")
        val audio = (0 until formats.length()).mapNotNull { formats.optJSONObject(it) }
            .filter { it.optString("mimeType").startsWith("audio/") }
        val tagged = audio.any { it.optJSONObject("audioTrack") != null }
        val sources = mutableMapOf<String, AudioSource>()
        val tracks = audio.mapNotNull { f ->
            val track = f.optJSONObject("audioTrack")
            val label = track?.optString("displayName").orEmpty()
            if (tagged && !Regex("""(?i)\boriginal\b""").containsMatchIn(label)) return@mapNotNull null
            if (f.has("drmFamilies") || f.has("licenseInfos") || f.optBoolean("isDrc")) return@mapNotNull null
            val mime = f.optString("mimeType").substringBefore(';').trim()
            if (mime !in setOf("audio/mp4", "audio/webm")) return@mapNotNull null
            val uri = runCatching { URI(f.optString("url")) }.getOrNull() ?: return@mapNotNull null
            if (uri.scheme != "https" || uri.host?.endsWith(".googlevideo.com") != true ||
                uri.userInfo != null || uri.port !in setOf(-1, 443)) return@mapNotNull null
            val length = f.optLong("contentLength", -1)
            val itag = f.optInt("itag", -1)
            if (length <= 1 || itag <= 0) return@mapNotNull null
            val key = "$itag:${track?.optString("id").orEmpty()}"
            val version = f.optString("lastModified").takeIf { it.matches(Regex("[0-9]+")) }
            sources[key] = AudioSource(uri.toURL(), length, null, "$key:$version", version != null, agent)
            AudioTrack(key, Voice.ORIGINAL, f.optInt("averageBitrate", f.optInt("bitrate", 0)))
        }
        val chosen = originalTrack(tracks) ?: throw AudioProblem("Нет прямой ссылки на оригинальное аудио")
        return sources.getValue(chosen.id)
    }
}
