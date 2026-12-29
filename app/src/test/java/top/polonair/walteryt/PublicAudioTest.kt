package top.polonair.walteryt

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PublicAudioTest {
    private val item = Episode("user", "12345678901", "Test", "Test", 0, 100000)

    private fun format(rate: Int, voice: String? = null) = JSONObject()
        .put("itag", rate).put("bitrate", rate).put("contentLength", "1500000")
        .put("lastModified", "1234").put("mimeType", "audio/webm; codecs=opus")
        .put("url", "https://example.googlevideo.com/audio/$rate")
        .apply { if (voice != null) put("audioTrack", JSONObject().put("displayName", voice).put("audioIsDefault", true)) }

    private fun player(vararg formats: JSONObject) = JSONObject()
        .put("playabilityStatus", JSONObject().put("status", "OK"))
        .put("videoDetails", JSONObject().put("videoId", item.videoId))
        .put("streamingData", JSONObject().put("adaptiveFormats", JSONArray(formats.toList())))

    @Test fun lowestOriginalWinsOverDefaultDub() {
        val audio = PublicAudio.select(item, player(format(32, "English"), format(96, "Russian original"),
            format(48, "Russian (Original)"), format(20)))
        assertEquals("/audio/48", audio.url.path)
        assertTrue(audio.resumable)
    }

    @Test fun noSilentReplacementOrUnsafeUrl() {
        for (f in listOf(format(32, "Dub"), format(32).put("contentLength", 1),
            format(32).put("url", "https://googlevideo.com.example.org/audio"),
            format(32).put("url", "").put("signatureCipher", "test"), format(32).put("drmFamilies", JSONArray()))) {
            assertThrows(AudioProblem::class.java) { PublicAudio.select(item, player(f)) }
        }
    }

    @Test fun unlabelledSingleTrackAndNoRevision() {
        val f = format(64).apply { remove("lastModified") }
        assertFalse(PublicAudio.select(item, player(f)).resumable)
    }

    @Test fun rejectMismatchedVideoAndLive() {
        val data = player(format(48))
        data.getJSONObject("videoDetails").put("isLive", true)
        assertThrows(AudioProblem::class.java) { PublicAudio.select(item, data) }
        assertThrows(AudioProblem::class.java) { PublicAudio.select(item.copy(videoId = "other"), player(format(48))) }
    }

    @Test fun unplayableShowsReasonWithoutLinks() {
        val data = player()
        val info = data.getJSONObject("playabilityStatus").put("status", "UNPLAYABLE")
        info.put("reason", "Video\nunavailable")
        assertTrue(assertThrows(AudioProblem::class.java) { PublicAudio.select(item, data) }
            .explanation.endsWith("UNPLAYABLE · Video unavailable"))
        info.put("reason", "https://example.org/private")
        assertTrue(assertThrows(AudioProblem::class.java) { PublicAudio.select(item, data) }
            .explanation.endsWith("UNPLAYABLE"))
    }
}
