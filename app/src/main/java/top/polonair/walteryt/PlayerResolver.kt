package top.polonair.walteryt

import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal enum class PlayerProfile(
    val client: String, val version: String, val number: String, val agent: String
) {
    TV("TVHTML5", "5.20260707", "7",
        "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1"),
    VISION("VISIONOS", "1.02", "101",
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 Version/26.0 Safari/605.1.15");

    fun context(): JSONObject {
        val fields = JSONObject().put("clientName", client).put("clientVersion", version)
            .put("hl", "en").put("userAgent", agent).put("utcOffsetMinutes", 0)
        when (this) {
            TV -> fields.put("deviceMake", "Samsung").put("deviceModel", "UKS9800")
                .put("osName", "Tizen").put("osVersion", "2.4.0")
                .put("tvAppInfo", JSONObject().put("appQuality", "TV_APP_QUALITY_FULL_ANIMATION"))
            VISION -> fields.put("deviceMake", "Apple").put("deviceModel", "RealityDevice17,1")
                .put("osName", "visionOS").put("osVersion", "26.5.23O471")
        }
        return JSONObject().put("client", fields)
    }
}

internal class NoDirectFormat(message: String) : AudioProblem(message)

internal class PlayerResolver(
    private val request: (Episode, PlayerProfile, String?, GuestPage?) -> JSONObject,
    private val now: () -> Long = System::currentTimeMillis,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val loadPage: ((Episode) -> GuestPage)? = null
) {
    private data class Cached(val account: String, val video: String, val sessionId: String?, val source: AudioSource, val until: Long)
    private val lock = Mutex()
    private var nextRequest = 0L
    @Volatile private var cached: Cached? = null
    @Volatile private var preferred = PlayerProfile.VISION

    fun invalidate(item: Episode) {
        if (cached?.let { it.account == item.accountId && it.video == item.videoId } == true) cached = null
    }

    fun confirmed(source: AudioSource) {
        PlayerProfile.entries.find { it.agent == source.userAgent }?.let { preferred = it }
    }

    suspend fun resolve(item: Episode, session: PlayerSession? = null): AudioSource = lock.withLock {
        session?.check(item)
        cached?.takeIf { it.account == item.accountId && it.video == item.videoId && it.sessionId == session?.id && now() < it.until }
            ?.let { return@withLock it.source }
        cached = null
        val page = if (session == null && loadPage != null) {
            val pause = nextRequest - now()
            if (pause > 0) wait(pause)
            nextRequest = now() + 5000
            loadPage(item)
        } else null
        currentCoroutineContext().ensureActive()
        val initial = page?.initial
        if (initial != null) {
            val started = now()
            try {
                val direct = PublicAudio.select(item, initial).copy(userAgent = GuestPage.AGENT)
                remember(item, null, initial, direct, started)
                return@withLock direct
            } catch (_: NoDirectFormat) {
                // A playable page without a direct format may need a player request.
            } catch (e: AudioProblem) {
                throw AudioProblem("Страница · ${e.explanation}", e.kind, e.until)
            }
        }
        val order = if (session != null) listOf(PlayerProfile.TV) else PlayerProfile.entries.sortedBy { it != preferred }
        for (profile in order) {
            val pause = nextRequest - now()
            if (pause > 0) wait(pause)
            val started = now()
            nextRequest = started + 5000
            val mode = if (session == null) profile.name else "TV · аккаунт"
            val response = request(item, profile, session?.token(item), page)
            session?.check(item)
            val source = try {
                PublicAudio.select(item, response, profile)
            } catch (e: NoDirectFormat) {
                if (profile == order.last()) throw NoDirectFormat("$mode · ${e.explanation}")
                continue
            } catch (e: AudioProblem) {
                throw AudioProblem("$mode · ${e.explanation}", e.kind, e.until)
            }
            remember(item, session?.id, response, source, started)
            return@withLock source
        }
        throw NoDirectFormat("Нет доступного аудио")
    }

    private fun remember(item: Episode, sessionId: String?, response: JSONObject, source: AudioSource, started: Long) {
        val ttl = response.optJSONObject("streamingData")?.optLong("expiresInSeconds", 0) ?: 0L
        val expiry = source.url.query?.split('&')?.firstOrNull { it.startsWith("expire=") }
            ?.substringAfter('=')?.toLongOrNull()?.takeIf { it in 1..Long.MAX_VALUE / 1000 }
        val until = minOf(started + ttl.coerceIn(0, 360) * 1000, expiry?.times(1000) ?: Long.MAX_VALUE) - 60000
        if (until > now()) cached = Cached(item.accountId, item.videoId, sessionId, source, until)
    }
}
