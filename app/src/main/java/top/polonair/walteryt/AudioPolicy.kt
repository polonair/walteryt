package top.polonair.walteryt

enum class Voice { ORIGINAL, DUBBED, UNKNOWN }
data class AudioTrack(val id: String, val voice: Voice, val bitrate: Int)
data class AudioFile(val account: Account, val videoId: String, val trackId: String,
                     val revision: String, val bytes: Long, val complete: Boolean)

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

    // Input is the displayed order for one account. Already cached tail items stay on disk.
    fun downloads(rows: List<Episode>) = prefix(
        rows.filter { it.section != Section.HISTORY && it.availability == Availability.AVAILABLE },
        aheadHours, Episode::remainingMs
    ).filter { it.audioUri == null }

    fun expiredHistory(rows: List<Episode>): List<Episode> {
        val history = rows.filter { it.section == Section.HISTORY }.asReversed()
        val retained = prefix(history, historyHours, Episode::durationMs)
        return history.drop(retained.size).filter { it.audioUri != null }
    }
}
