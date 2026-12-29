package top.polonair.walteryt

import org.json.JSONObject
import org.json.JSONTokener
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.URL
import javax.net.ssl.HttpsURLConnection

// One short-lived browser context per resolution. No account data or app-wide cookie handler.
internal class GuestPage private constructor(
    private val jar: CookieManager,
    val visitor: String?,
    val initial: JSONObject?
) {
    fun attach(connection: HttpsURLConnection, client: JSONObject) {
        require(connection.url.protocol == "https" && connection.url.host == "www.youtube.com")
        connection.setRequestProperty("Origin", ORIGIN)
        connection.setRequestProperty("Accept-Language", LANGUAGE)
        val cookies = jar.get(connection.url.toURI(), emptyMap())["Cookie"].orEmpty()
        if (cookies.isNotEmpty()) connection.setRequestProperty("Cookie", cookies.joinToString("; "))
        visitor?.let {
            client.put("timeZone", "UTC")
            client.put("visitorData", it)
            connection.setRequestProperty("X-Goog-Visitor-Id", it)
        }
    }

    companion object {
        const val ORIGIN = "https://www.youtube.com"
        const val LANGUAGE = "en-US,en;q=0.9"
        const val AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
        private val marker = Regex("""(?:\bytInitialPlayerResponse\s*=|window\["ytInitialPlayerResponse"\]\s*=)\s*(?=\{)""")
        private val visitorField = Regex(""""(?:VISITOR_DATA|visitorData)"\s*:\s*"([A-Za-z0-9._%+=/-]{1,2048})"""")

        fun parse(html: String, jar: CookieManager = CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER)): GuestPage {
            val start = marker.find(html)?.range?.last?.plus(1)
            val player = start?.let {
                runCatching { JSONTokener(html.substring(it)).nextValue() as? JSONObject }.getOrNull()
            }
            val visitor = visitorField.find(html)?.groupValues?.get(1)
            if (player == null && visitor == null) throw AudioProblem("Страница YouTube · нет данных плеера")
            return GuestPage(jar, visitor, player)
        }

        fun load(item: Episode): GuestPage {
            require(item.videoId.matches(Regex("[A-Za-z0-9_-]{11}")))
            val url = URL("$ORIGIN/watch?v=${item.videoId}&hl=en")
            val conn = url.openConnection() as HttpsURLConnection
            try {
                conn.connectTimeout = 10000
                conn.readTimeout = 15000
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", AGENT)
                conn.setRequestProperty("Accept-Language", LANGUAGE)
                val code = conn.responseCode
                if (code != 200) throw httpProblem("Страница YouTube", code, conn.getHeaderField("Retry-After"))
                val jar = CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER)
                val cookies = conn.headerFields.entries.firstOrNull { it.key.equals("Set-Cookie", true) }?.value.orEmpty()
                jar.put(url.toURI(), mapOf("Set-Cookie" to cookies))
                val html = conn.inputStream.bufferedReader().use { reader ->
                    val text = StringBuilder()
                    val block = CharArray(16384)
                    while (text.length < 6 * 1024 * 1024) {
                        val count = reader.read(block)
                        if (count < 0) break
                        text.append(block, 0, count)
                    }
                    text.toString()
                }
                return parse(html, jar)
            } finally { conn.disconnect() }
        }
    }
}
