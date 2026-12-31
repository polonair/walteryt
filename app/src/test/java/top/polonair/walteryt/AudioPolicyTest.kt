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

    @Test fun pruningRemovesOnlyExpiredAudioEvenAfterResorting() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val files = (1..5).map { java.io.File(dir, "$it.wav").apply { writeText("audio") } }
            val rows = files.mapIndexed { i, file ->
                val item = episode(i).copy(audioUri = file.toURI().toString())
                if (i < 3) item.toHistory(i.toLong(), false) else item
            }
            val kept = AudioWindow(historyHours = 1).prune(rows.ordered(Order.NEWEST), dir)
            assertEquals(listOf(false, false, true, true, true), files.map { it.exists() })
            assertEquals(rows[0].copy(audioUri = null), kept.first())
            assertEquals(rows.size, kept.size)
            assertEquals(setOf(rows[3], rows[4]), kept.takeLast(2).toSet())
        } finally { dir.deleteRecursively() }
    }

    @Test fun cachedTailCoversNewShortUntilPlaybackConsumesTime() {
        val window = AudioWindow(1)
        val short = episode(0).copy(durationMs = 15000)
        val cached = (1..3).map { episode(it).copy(durationMs = hour / 3, audioUri = "file-$it") }
        val rows = cached + short
        for (order in Order.entries) assertTrue(window.downloads(rows.ordered(order)).isEmpty())
        val playing = cached.first().copy(section = Section.CURRENT, positionMs = 300000)
        val played = listOf(playing, short) + cached.drop(1)
        assertEquals(300000L, window.deficit(played))
        assertEquals(listOf(short), window.downloads(played))
    }

    @Test fun onlyCurrentUsesRemainingTimeAndHistoryNeverCounts() {
        val window = AudioWindow(1)
        val ready = episode(1).copy(positionMs = hour - 1, audioUri = "file")
        val missing = episode(2)
        assertEquals(0L, window.deficit(listOf(ready, missing)))
        assertEquals(hour, window.deficit(listOf(ready.toHistory(1, false), missing)))
        assertEquals(0L, window.deficit(listOf(ready.copy(availability = Availability.REMOVED))))
        assertEquals(hour, window.deficit(listOf(missing.copy(section = Section.CURRENT))))
    }

    @Test fun offlineReserveCountsReadyCurrentRemainderAndAllReadyNextFilesOnly() {
        val current = episode(0).copy(section = Section.CURRENT, positionMs = 12 * 60_000L, audioUri = "file:current")
        val first = episode(1).copy(audioUri = "file:first")
        val second = episode(2).copy(audioUri = "file:second")
        val notReady = episode(3).copy(durationMs = 20 * 60_000L)
        val history = episode(4).copy(durationMs = 30 * 60_000L, audioUri = "file:history")
            .toHistory(1, false)
        val rows = listOf(current, first, second, notReady, history)
        assertEquals(2 * hour + 48 * 60_000L, cachedAheadMs(rows))
    }

    @Test fun offlineLabelRoundsPartialMinutesUpAndFormatsHours() {
        assertEquals("2 ч 48 мин", offlineTimeLabel(2 * hour + 48 * 60_000L))
        assertEquals("1 ч 1 мин", offlineTimeLabel(hour + 1))
        assertEquals("0 мин", offlineTimeLabel(0))
    }
}
