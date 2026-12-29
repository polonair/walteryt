package top.polonair.walteryt

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlayerResolverTest {
    private val item = Episode("user", "12345678901", "Test", "Test", 0, 100000)
    private fun response(id: String) = JSONObject("""{
        "playabilityStatus":{"status":"OK"}, "videoDetails":{"videoId":"$id"},
        "streamingData":{"expiresInSeconds":"120","adaptiveFormats":[
          {"mimeType":"audio/mp4","itag":140,"bitrate":64000,"contentLength":"900000",
          "url":"https://example.googlevideo.com/a","lastModified":"1234"}]}}""")

    @Test fun guestUsesVisionFirstWhenPageHasOnlyIndirectFormats() = runBlocking {
        val calls = mutableListOf<PlayerProfile>()
        val resolver = PlayerResolver({ row, profile, token, page ->
            assertNull(token)
            assertEquals("guest", page?.visitor)
            calls.add(profile)
            response(row.videoId)
        }, { 0L }, {}, { row ->
            val data = response(row.videoId)
            data.getJSONObject("streamingData").getJSONArray("adaptiveFormats").getJSONObject(0)
                .apply { remove("url"); put("signatureCipher", "indirect") }
            GuestPage.parse("""{"visitorData":"guest"};var ytInitialPlayerResponse = $data;""")
        })
        assertEquals(PlayerProfile.VISION.agent, resolver.resolve(item).userAgent)
        assertEquals(listOf(PlayerProfile.VISION), calls)
    }

    @Test fun limitedFallbackRemembersOnlyValidatedProfile() = runBlocking {
        var clock = 0L
        val calls = mutableListOf<PlayerProfile>()
        val resolver = PlayerResolver({ row, profile, _, _ ->
            calls.add(profile)
            response(row.videoId).apply { if (profile == PlayerProfile.VISION) remove("streamingData") }
        }, { clock }, { clock += it })
        val result = resolver.resolve(item)
        assertEquals(5000L, clock)
        assertEquals(listOf(PlayerProfile.VISION, PlayerProfile.TV), calls)
        assertEquals(PlayerProfile.TV.agent, result.userAgent)
        resolver.confirmed(result)
        resolver.resolve(item.copy(videoId = "abcdefghijk"))
        assertEquals(3, calls.size)
        assertEquals(PlayerProfile.TV, calls.last())
    }

    @Test fun cacheIsScopedAndExpiresEarly() = runBlocking {
        var requests = 0
        var now = 0L
        val resolver = PlayerResolver({ row, _, _, _ -> requests++; response(row.videoId) }, { now }, { now += it })
        resolver.resolve(item)
        resolver.resolve(item)
        assertEquals(1, requests)
        now += 60000
        resolver.resolve(item)
        resolver.resolve(item.copy(accountId = "second"))
        assertEquals(3, requests)
        resolver.invalidate(item.copy(accountId = "second"))
        resolver.resolve(item.copy(accountId = "second"))
        assertEquals(4, requests)
    }

    @Test fun noProfileCyclingOnDenial() = runBlocking {
        for (code in listOf("LOGIN_REQUIRED", "UNPLAYABLE", "ERROR", "429")) {
            var requests = 0
            val resolver = PlayerResolver({ _, _, _, _ ->
                requests++
                if (code == "429") throw httpProblem("player", 429, null)
                JSONObject("""{"playabilityStatus":{"status":"$code"}}""")
            })
            assertTrue(runCatching { resolver.resolve(item) }.exceptionOrNull() is AudioProblem)
            assertEquals(1, requests)
        }
    }

    @Test fun rejectAutoDubEvenWithMisleadingLabel() {
        val data = response(item.videoId)
        data.getJSONObject("streamingData").getJSONArray("adaptiveFormats").getJSONObject(0)
            .put("audioTrack", JSONObject("""{"isAutoDubbed":true,"displayName":"Original"}"""))
        assertThrows(NoDirectFormat::class.java) { PublicAudio.select(item, data) }
    }

    @Test fun signedRequestIsTvOnlyAndCannotReuseGuestOrOtherSessionCache() = runBlocking {
        var now = 0L
        val seen = mutableListOf<String?>()
        val resolver = PlayerResolver({ row, profile, token, _ ->
            assertEquals(if (token == null) PlayerProfile.VISION else PlayerProfile.TV, profile)
            seen.add(token)
            response(row.videoId)
        }, { now }, { now += it })
        val first = PlayerSession("one", item.accountId, { true }) { "first" }
        resolver.resolve(item)
        resolver.resolve(item, first)
        resolver.resolve(item, first)
        resolver.resolve(item, PlayerSession("two", item.accountId, { true }) { "second" })
        resolver.resolve(item)
        assertEquals(listOf(null, "first", "second", null), seen)
    }

    @Test fun changedSessionOrMissingGrantStopsBeforePlayerRequest() = runBlocking {
        var active = true
        var calls = 0
        val resolver = PlayerResolver({ row, _, _, _ -> calls++; response(row.videoId) }, { 0L }, {})
        val changed = PlayerSession("one", item.accountId, { active }) { active = false; "old" }
        val missing = PlayerSession("two", item.accountId, { true }) { null }
        val other = PlayerSession("three", "other", { true }) { "wrong" }
        for (session in listOf(changed, missing, other)) {
            assertTrue(runCatching { resolver.resolve(item, session) }.exceptionOrNull() is AudioProblem)
        }
        assertEquals(0, calls)
    }

    @Test fun signedDenialAndMissingFormatsNeverRetryAnonymously() = runBlocking {
        for (status in listOf("LOGIN_REQUIRED", "OK")) {
            var calls = 0
            val resolver = PlayerResolver({ row, _, token, _ ->
                assertEquals("grant", token)
                calls++
                response(row.videoId).apply {
                    getJSONObject("playabilityStatus").put("status", status)
                    remove("streamingData")
                }
            })
            val session = PlayerSession("id", item.accountId, { true }) { "grant" }
            val failure = runCatching { resolver.resolve(item, session) }.exceptionOrNull()
            assertTrue(failure is AudioProblem)
            assertEquals(1, calls)
        }
    }

    @Test fun directPageAvoidsPlayerAndCachesSource() = runBlocking {
        var pages = 0
        val resolver = PlayerResolver({ _, _, _, _ -> error("unexpected player") }, loadPage = {
            pages++
            val data = response(it.videoId).put("title", "Nested } text")
            GuestPage.parse("<script>var ytInitialPlayerResponse = $data;</script>")
        })
        assertEquals(GuestPage.AGENT, resolver.resolve(item).userAgent)
        resolver.resolve(item)
        assertEquals(1, pages)
    }

    @Test fun playablePageWithoutFormatsSuppliesVisitorAfterPause() = runBlocking {
        var clock = 0L
        val resolver = PlayerResolver({ row, _, token, page ->
            assertNull(token)
            assertEquals("abc%3D", page?.visitor)
            response(row.videoId)
        }, { clock }, { clock += it }, {
            val data = response(it.videoId).apply { remove("streamingData") }
            GuestPage.parse("""{"VISITOR_DATA":"abc%3D"};window["ytInitialPlayerResponse"]=$data;""")
        })
        resolver.resolve(item)
        assertEquals(5000L, clock)
    }

    @Test fun guestDenialStopsBeforePlayer() = runBlocking {
        val resolver = PlayerResolver({ _, _, _, _ -> error("unexpected player") }, loadPage = {
            GuestPage.parse("""ytInitialPlayerResponse={"playabilityStatus":{"status":"LOGIN_REQUIRED"}};""")
        })
        val failure = runCatching { resolver.resolve(item) }.exceptionOrNull()
        assertEquals(Refusal.LOGIN, (failure as AudioProblem).kind)
    }

    @Test fun signedPlaybackNeverOpensGuestPage() = runBlocking {
        val resolver = PlayerResolver({ row, _, _, page ->
            assertNull(page)
            response(row.videoId)
        }, loadPage = { error("unexpected guest page") })
        val session = PlayerSession("one", item.accountId, { true }) { "grant" }
        assertEquals(900000L, resolver.resolve(item, session).length)
    }

    @Test fun malformedPageDoesNotLeakHtml() {
        val failure = assertThrows(AudioProblem::class.java) { GuestPage.parse("ytInitialPlayerResponse={secret") }
        assertFalse(failure.explanation.contains("secret"))
    }

    @Test fun directUrlLengthMustBeUnambiguous() {
        val data = response(item.videoId)
        val format = data.getJSONObject("streamingData").getJSONArray("adaptiveFormats").getJSONObject(0)
        format.remove("contentLength")
        format.put("url", "https://example.googlevideo.com/a?itag=140&clen=900000")
        assertEquals(900000L, PublicAudio.select(item, data).length)
        format.put("url", "https://example.googlevideo.com/a?clen=2&clen=3")
        assertThrows(NoDirectFormat::class.java) { PublicAudio.select(item, data) }
    }
}
