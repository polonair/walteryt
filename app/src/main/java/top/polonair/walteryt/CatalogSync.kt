package top.polonair.walteryt

import androidx.room.withTransaction
import java.time.LocalDate
import java.time.ZoneId

data class ScanPolicy(
    val since: LocalDate = LocalDate.now().minusDays(7),
    val zone: ZoneId = ZoneId.systemDefault(),
    val excludedChannels: Set<String> = emptySet()
)

sealed interface CatalogEvent {
    data class Published(val channelId: String, val item: Episode) : CatalogEvent
    data class Removed(val videoId: String) : CatalogEvent
    data class TemporaryFailure(val videoId: String) : CatalogEvent
}

// Only explicit removal from the source can evict an existing record.
fun reconcile(account: Account, previous: List<Episode>, events: List<CatalogEvent>,
              policy: ScanPolicy): List<Episode> {
    require(previous.all { it.accountId == account.id })
    val cutoff = policy.since.atStartOfDay(policy.zone).toInstant().toEpochMilli()
    val rows = previous.associateByTo(linkedMapOf()) { it.videoId }
    for (event in events) when (event) {
        is CatalogEvent.TemporaryFailure -> Unit
        is CatalogEvent.Removed -> {
            val item = rows[event.videoId] ?: continue
            if (item.section == Section.NEXT && item.audioUri == null) rows.remove(event.videoId)
            else rows[event.videoId] = item.copy(availability = Availability.REMOVED)
        }
        is CatalogEvent.Published -> {
            val item = event.item
            require(item.accountId == account.id && item.availability != Availability.REMOVED)
            val old = rows[item.videoId]
            if (old == null && (item.publishedMs < cutoff || event.channelId in policy.excludedChannels)) continue
            rows[item.videoId] = item.copy(section = old?.section ?: Section.NEXT,
                positionMs = old?.positionMs ?: 0, heardMs = old?.heardMs, audioUri = old?.audioUri)
        }
    }
    return rows.values.toList()
}

suspend fun Library.mergeCatalog(account: Account, events: List<CatalogEvent>, policy: ScanPolicy) =
    withTransaction {
        val dao = queue()
        val before = dao.read(account.id)
        val after = reconcile(account, before, events, policy).associateBy { it.videoId }
        dao.remove(before.filterNot { it.videoId in after })
        dao.upsert(after.values.toList())
    }
