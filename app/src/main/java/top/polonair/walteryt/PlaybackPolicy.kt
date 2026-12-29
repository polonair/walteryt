package top.polonair.walteryt

data class PlaybackOptions(
    val speedTenths: Int = 10,
    val backSeconds: Int = 15,
    val aheadSeconds: Int = 30,
    val skipEpisodes: Boolean = false
) {
    init {
        require(speedTenths in 5..30)
        require(backSeconds in 5..60 && aheadSeconds in 5..60)
    }

    fun seek(position: Long, duration: Long, forward: Boolean): Long =
        (position + (if (forward) aheadSeconds else -backSeconds) * 1000L).coerceIn(0, duration)
}

fun resumeAt(position: Long, pauseMs: Long) =
    if (pauseMs >= 300_000) (position - 5000).coerceAtLeast(0) else position

class SleepTimer {
    var deadline: Long? = null
        private set
    var endOfEpisode = false
        private set

    fun set(minutes: Int?, now: Long) {
        require(minutes == null || minutes == 0 || minutes in 5..120)
        endOfEpisode = minutes == 0
        deadline = minutes?.takeIf { it > 0 }?.let { now + it * 60_000L }
    }

    fun consume(now: Long, ended: Boolean): Boolean {
        if (!(ended && endOfEpisode) && deadline?.let { it <= now } != true) return false
        set(null, now)
        return true
    }
}

fun youtubeLink(videoId: String, positionMs: Long): String? {
    if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) return null
    return "https://www.youtube.com/watch?v=$videoId&t=${positionMs.coerceAtLeast(0) / 1000}s"
}
