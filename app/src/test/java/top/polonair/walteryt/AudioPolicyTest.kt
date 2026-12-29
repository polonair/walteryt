package top.polonair.walteryt

import org.junit.Assert.*
import org.junit.Test

class AudioPolicyTest {
    private val hour = 3600000L
    private fun episode(n: Int) = Episode("user", n.toString(), "Title", "Author", n.toLong(), hour)

    @Test fun chooseOriginalBeforeBitrate() {
        val dubbed = AudioTrack("dub", Voice.DUBBED, 32)
        val unknown = AudioTrack("unknown", Voice.UNKNOWN, 16)
        val original = AudioTrack("orig", Voice.ORIGINAL, 48)
        assertEquals(original, originalTrack(listOf(unknown, dubbed, original, original.copy(bitrate = 128))))
        assertNull(originalTrack(listOf(unknown, dubbed)))
    }

    @Test fun remainingTimeAndWholeBoundary() {
        val current = episode(0).copy(section = Section.CURRENT, audioUri = "file", positionMs = hour / 2)
        val waiting = episode(-1).copy(availability = Availability.WAITING)
        val rows = listOf(current, waiting) + (1..25).map(::episode)
        for (h in listOf(1, 3, 24)) {
            val window = AudioWindow(aheadHours = h)
            assertEquals((1..h).map(::episode), window.downloads(rows))
        }
        assertEquals(listOf(episode(1), episode(2)), AudioWindow().downloads(rows.drop(1)).take(2))
        assertEquals(3, AudioWindow().downloads(rows.drop(1)).size)
    }

    @Test fun historyCountsFullLengthsAndPreservesQueue() {
        val heard = (1..25).map { episode(it).copy(audioUri = "local-$it", durationMs = 4200000,
            positionMs = 4100000).toHistory(it.toLong(), false) }
        val tail = episode(42).copy(audioUri = "keep")
        for (h in listOf(1, 3, 24)) {
            val expired = AudioWindow(historyHours = h).expiredHistory(heard + tail)
            assertEquals(25 - (h * 60 + 69) / 70, expired.size)
            assertFalse(tail in expired)
            assertEquals("1", expired.last().videoId)
        }
    }
}
