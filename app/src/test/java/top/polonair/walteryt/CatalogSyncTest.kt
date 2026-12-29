package top.polonair.walteryt

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class CatalogSyncTest {
    private val user = Account("u")
    private val day = LocalDate.of(2026, 12, 29)
    private val policy = ScanPolicy(day.minusDays(7), ZoneOffset.UTC, setOf("exclude"))
    private val start = policy.since.atStartOfDay(policy.zone).toInstant().toEpochMilli()
    private fun row(id: String) = Episode(user.id, id, id, "Studio", start, 30000)
    private fun publish(row: Episode) = CatalogEvent.Published("include", row)

    @Test fun multiplePagesAndInclusiveDate() {
        val old = row("retained").copy(publishedMs = 0, section = Section.HISTORY, positionMs = 50)
        val page = listOf(publish(row("early").copy(publishedMs = start - 1)),
            CatalogEvent.Published("exclude", row("excluded")), publish(row("short")))
        val first = reconcile(user, listOf(old), page, policy)
        val again = reconcile(user, first, page + publish(row("later")), policy)
        assertEquals(listOf(old, row("short"), row("later")), again)
        assertEquals(again, reconcile(user, again, page, policy.copy(since = day)))
    }

    @Test fun liveBecomesAvailableEvenAfterCutoffMoves() {
        val waiting = row("live").copy(availability = Availability.WAITING)
        val before = reconcile(user, listOf(row("other")), listOf(publish(waiting)), policy)
        for (order in Order.entries) assertEquals(waiting, before.ordered(order).last())
        assertEquals(listOf(row("other")), AudioWindow().downloads(before))
        assertEquals(row("live"), reconcile(user, before, listOf(publish(row("live"))), policy.copy(since = day)).last())
    }

    @Test fun removalVersusFailure() {
        val rows = listOf(row("pending"), row("cached").copy(audioUri = "file"),
            row("heard").toHistory(42, false), row("timeout"))
        val events = rows.take(3).map { CatalogEvent.Removed(it.videoId) } + CatalogEvent.TemporaryFailure("timeout")
        val kept = reconcile(user, rows, events, policy)
        assertEquals(listOf("cached", "heard", "timeout"), kept.map { it.videoId })
        assertEquals("file", kept.first().audioUri)
        assertEquals(42L, kept[1].heardMs)
        assertEquals(rows.last(), kept.last())
    }

    @Test fun advanceSkipsMissingAndStopsWhenEmpty() {
        val queue = listOf(row("now").copy(section = Section.CURRENT), row("b"), row("c"),
            row("d").copy(audioUri = "local"))
        val after = queue.afterEnd(Order.SHORTEST, 7, false)
        assertEquals(queue.subList(1, 3), after.subList(1, 3))
        assertEquals(Section.CURRENT, after.last().section)
        assertFalse(after.afterEnd(Order.SHORTEST, 8, false).any { it.section == Section.CURRENT })
        assertEquals(Section.NEXT, queue.afterEnd(Order.SHORTEST, 7, true).last().section)
    }
}
