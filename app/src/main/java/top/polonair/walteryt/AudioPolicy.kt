package top.polonair.walteryt

enum class Voice { ORIGINAL, DUBBED, UNKNOWN }
data class AudioTrack(val id: String, val voice: Voice, val bitrate: Int)
data class AudioFile(val account: Account, val videoId: String, val trackId: String,
                     val revision: String, val bytes: Long, val complete: Boolean)

internal fun cachedAheadMs(rows: List<Episode>): Long = rows
    .filter { it.section != Section.HISTORY && it.audioUri != null }
    .sumOf { if (it.section == Section.CURRENT) it.remainingMs else it.durationMs }

internal fun offlineTimeLabel(milliseconds: Long): String {
    val minutes = (milliseconds.coerceAtLeast(0) + 59_999) / 60_000
    return if (minutes < 60) "$minutes мин" else "${minutes / 60} ч ${minutes % 60} мин"
}

fun originalTrack(tracks: List<AudioTrack>) = tracks
    .filter { it.voice == Voice.ORIGINAL && it.bitrate > 0 }
    .minByOrNull { it.bitrate }

data class AudioWindow(val aheadHours: Int = 3, val historyHours: Int = 3) {
    init { require(aheadHours in 1..24 && historyHours in 1..24) }

    private fun prefix(items: List<Episode>, hours: Int, length: (Episode) -> Long): List<Episode> {
        var budget = hours * 3_600_000L
        return items.takeWhile {
            if (budget <= 0) false else {
                budget -= length(it)
                true
            }
        }
    }

    private fun contribution(item: Episode) =
        if (item.section == Section.CURRENT) item.remainingMs else item.durationMs

    fun deficit(rows: List<Episode>): Long {
        val cached = cachedAheadMs(rows)
        return (aheadHours * 3_600_000L - cached).coerceAtLeast(0)
    }

    // Sorting only ranks missing files. A cached tail still counts toward the reserve.
    fun downloads(rows: List<Episode>, postponed: (Episode) -> Boolean = { false }): List<Episode> {
        var remaining = deficit(rows)
        if (remaining == 0L) return emptyList()
        val (deferred, ready) = rows.filter {
            it.section != Section.HISTORY && it.availability == Availability.AVAILABLE && it.audioUri == null
        }.partition(postponed)
        val missing = ready.takeWhile {
            if (remaining <= 0) false else {
                remaining -= contribution(it)
                true
            }
        }
        return if (remaining > 0) missing + deferred else missing
    }

    fun expiredHistory(rows: List<Episode>): List<Episode> {
        val history = rows.filter { it.section == Section.HISTORY }.asReversed()
        val retained = prefix(history, historyHours, Episode::durationMs)
        return history.drop(retained.size).filter { it.audioUri != null }
    }
}

// Unlink only unreferenced files owned by this account. Never delete assets or shared files.
fun AudioWindow.prune(rows: List<Episode>, directory: java.io.File): List<Episode> {
    val expired = expiredHistory(rows).toSet()
    val retained = rows.filterNot { it in expired }.mapNotNull { it.audioUri }.toSet()
    return rows.map { item ->
        val uri = item.audioUri ?: return@map item
        if (item !in expired || uri in retained || !uri.startsWith("file:")) return@map item
        val file = java.io.File(java.net.URI(uri)).canonicalFile
        if (file.parentFile == directory.canonicalFile && (!file.exists() || file.isFile && file.delete())) {
            item.copy(audioUri = null)
        } else item
    }
}
