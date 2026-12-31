package top.polonair.walteryt

import org.junit.Assert.*
import org.junit.Test

class QueueTest {
    private val a = Episode("user", "a", "A", "Channel", 1, 20000, Section.CURRENT, 5000, audioUri = "a")
    private val b = a.copy(videoId = "b", publishedMs = 3, durationMs = 10000, section = Section.NEXT)
    private val c = b.copy(videoId = "c", publishedMs = 2, durationMs = 30000)

    @Test fun accountIsolation() {
        val other = a.copy(accountId = "second", positionMs = 0, audioUri = null)
        val rows = listOf(a, other).associateBy { it.accountId to it.videoId }
        assertEquals(5000L, rows.getValue("user" to "a").positionMs)
        assertNull(rows.getValue("second" to "a").audioUri)
        assertThrows(IllegalArgumentException::class.java) { listOf(a, other).select("a") }
    }

    @Test fun fourOrdersKeepHistoryCurrentAndWaitingSeparate() {
        val waiting = b.copy(videoId = "w", availability = Availability.WAITING, audioUri = null)
        val old = b.copy(videoId = "h").toHistory(10, true)
        val rows = listOf(waiting, b, old, a, c)
        for ((order, ids) in mapOf(Order.OLDEST to "hacbw", Order.NEWEST to "habcw",
            Order.SHORTEST to "habcw", Order.LONGEST to "hacbw")) {
            assertEquals(ids, rows.ordered(order).joinToString("") { it.videoId })
        }
    }

    @Test fun tiesAreStableWhenNewEpisodesArrive() {
        val newer = b.copy(videoId = "z", publishedMs = 4)
        val older = b.copy(videoId = "x", publishedMs = 1)
        val input = listOf(newer, b, older, b.copy(videoId = "a"))
        assertEquals(listOf("x", "a", "b", "z"), input.ordered(Order.SHORTEST).map { it.videoId })
    }

    @Test fun switchAndReplay() {
        val rows = listOf(a, b.toHistory(1, false), c).select("b")
        assertEquals(a.copy(section = Section.NEXT), rows.first())
        assertEquals(5000L, rows.single { it.section == Section.CURRENT }.positionMs)
        assertEquals(0L, rows[1].toHistory(2, true).positionMs)
        assertEquals(c, rows.last())
    }

    @Test fun explicitPreviousAndNextSkipUnavailableItems() {
        val recent = b.copy(videoId = "recent", section = Section.HISTORY, audioUri = "file:recent", heardMs = 30)
        val old = b.copy(videoId = "old", section = Section.HISTORY, audioUri = "file:old", heardMs = 10)
        val current = a.copy(audioUri = "file:current")
        val pending = b.copy(videoId = "pending", section = Section.NEXT, audioUri = null)
        val next = b.copy(videoId = "next", section = Section.NEXT, audioUri = "file:next")
        val waiting = b.copy(videoId = "waiting", section = Section.NEXT, audioUri = "file:waiting", availability = Availability.WAITING)
        val rows = listOf(old, current, pending, recent, waiting, next)
        assertEquals("recent", rows.adjacentPlayable(false, Order.SHORTEST)?.videoId)
        assertEquals("next", rows.adjacentPlayable(true, Order.SHORTEST)?.videoId)
        assertNull(listOf(current, pending).adjacentPlayable(true, Order.SHORTEST))
        assertEquals("old", listOf(current, old).adjacentPlayable(false, Order.SHORTEST)?.videoId)
    }
}
