package top.polonair.walteryt

import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

open class AudioProblem(val explanation: String, val kind: Refusal = Refusal.ITEM, val until: Long = 0) : IOException(explanation)

internal object PublicAudio {
    val resolver = PlayerResolver(::request, loadPage = { GuestPage.load(it) })

    // Never propagate the bearer to redirects, alternate profiles or media hosts.
    private fun request(item: Episode, profile: PlayerProfile, token: String?, page: GuestPage?): JSONObject {
        require(page == null || token == null)
        val context = profile.context()
        val body = JSONObject().put("videoId", item.videoId)
            .put("context", context)
        val conn = URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", profile.agent)
            conn.setRequestProperty("X-YouTube-Client-Name", profile.number)
            conn.setRequestProperty("X-YouTube-Client-Version", profile.version)
            if (profile == PlayerProfile.TV) conn.setRequestProperty("Referer", "https://www.youtube.com/tv")
            if (token != null) {
                require(profile == PlayerProfile.TV)
                conn.useCaches = false
                conn.setRequestProperty("Authorization", "Bearer $token")
            }
            page?.attach(conn, context.getJSONObject("client"))
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code == 403 && token != null) throw signedDenial(conn)
            if (code != 200) throw httpProblem(if (token == null) "Плеер YouTube" else "TV · аккаунт", code, conn.getHeaderField("Retry-After"))
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally { conn.disconnect() }
    }

    fun select(item: Episode, player: JSONObject, profile: PlayerProfile = PlayerProfile.TV): AudioSource {
        val status = player.optJSONObject("playabilityStatus")?.optString("status")
        if (status == "LOGIN_REQUIRED") {
            val reason = player.optJSONObject("playabilityStatus")?.optString("reason").orEmpty()
            if (reason.contains("bot", true) || reason.contains("unusual traffic", true))
                throw AudioProblem("YouTube требует проверки пользователя", Refusal.LOGIN)
            throw AudioProblem("YouTube требует входа для воспроизведения. Подписки доступны отдельно", Refusal.LOGIN)
        }
        if (status == "UNPLAYABLE") {
            val info = player.getJSONObject("playabilityStatus")
            val reason = info.optString("reason").ifBlank {
                info.optJSONObject("errorScreen")?.optJSONObject("playerErrorMessageRenderer")
                    ?.optJSONObject("reason")?.optString("simpleText").orEmpty()
            }.replace(Regex("""\s+"""), " ").trim()
            val detail = reason.takeIf { it.isNotBlank() && !it.contains("://") && !it.contains("@") }
                ?.take(160)?.let { " · $it" }.orEmpty()
            throw AudioProblem("Плеер YouTube · UNPLAYABLE$detail")
        }
        if (status != "OK") throw AudioProblem("Плеер YouTube · ${status ?: "нет ответа"}")
        val details = player.optJSONObject("videoDetails")
        if (details?.optString("videoId") != item.videoId || details.optBoolean("isLive") || details.optBoolean("isUpcoming"))
            throw AudioProblem("Запись пока недоступна")
        val formats = player.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")
            ?: throw NoDirectFormat("Нет отдельных аудиоформатов")
        val audio = (0 until formats.length()).mapNotNull { formats.optJSONObject(it) }
            .filter { it.optString("mimeType").startsWith("audio/") }
        val tagged = audio.any { it.optJSONObject("audioTrack") != null }
        val sources = mutableMapOf<String, AudioSource>()
        val tracks = audio.mapNotNull { f ->
            val track = f.optJSONObject("audioTrack")
            if (track?.optBoolean("isAutoDubbed") == true || track?.optBoolean("isDescriptive") == true) return@mapNotNull null
            val label = track?.optString("displayName").orEmpty()
            if (tagged && !Regex("""(?i)\boriginal\b""").containsMatchIn(label)) return@mapNotNull null
            if (f.has("drmFamilies") || f.has("licenseInfos") || f.optBoolean("isDrc")) return@mapNotNull null
            val mime = f.optString("mimeType").substringBefore(';').trim()
            if (mime !in setOf("audio/mp4", "audio/webm")) return@mapNotNull null
            val uri = runCatching { URI(f.optString("url")) }.getOrNull() ?: return@mapNotNull null
            if (uri.scheme != "https" || uri.host?.endsWith(".googlevideo.com") != true ||
                uri.userInfo != null || uri.port !in setOf(-1, 443)) return@mapNotNull null
            val length = if (f.has("contentLength")) f.optLong("contentLength", -1) else
                uri.rawQuery?.split('&')?.singleOrNull { it.startsWith("clen=") }
                    ?.substringAfter('=')?.toLongOrNull() ?: -1L
            val itag = f.optInt("itag", -1)
            if (length <= 1 || itag <= 0) return@mapNotNull null
            val key = "$itag:${track?.optString("id").orEmpty()}"
            val version = f.optString("lastModified").takeIf { it.matches(Regex("[0-9]+")) }
            sources[key] = AudioSource(uri.toURL(), length, null, "$key:$version", version != null, profile.agent)
            AudioTrack(key, Voice.ORIGINAL, f.optInt("averageBitrate", f.optInt("bitrate", 0)))
        }
        val chosen = originalTrack(tracks) ?: throw NoDirectFormat("Нет прямой ссылки на оригинальное аудио")
        return sources.getValue(chosen.id)
    }
}
