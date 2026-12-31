package top.polonair.walteryt

import androidx.room.*

enum class Section { HISTORY, CURRENT, NEXT }
enum class Availability { AVAILABLE, WAITING, REMOVED }
enum class Order { OLDEST, NEWEST, SHORTEST, LONGEST }

data class Account(val id: String)

@Entity(primaryKeys = ["accountId", "videoId"])
data class Episode(
    val accountId: String,
    val videoId: String,
    val title: String,
    val channel: String,
    val publishedMs: Long,
    val durationMs: Long,
    val section: Section = Section.NEXT,
    val positionMs: Long = 0,
    val heardMs: Long? = null,
    val availability: Availability = Availability.AVAILABLE,
    val audioUri: String? = null
) {
    val remainingMs get() = (durationMs - positionMs).coerceAtLeast(0)
}

fun List<Episode>.ordered(order: Order): List<Episode> {
    val byKey = when (order) {
        Order.OLDEST -> compareBy(Episode::publishedMs)
        Order.NEWEST -> compareByDescending(Episode::publishedMs)
        Order.SHORTEST -> compareBy(Episode::durationMs)
        Order.LONGEST -> compareByDescending(Episode::durationMs)
    }
    val next = filter { it.section == Section.NEXT }
    return filter { it.section == Section.HISTORY }.sortedBy { it.heardMs } +
        filter { it.section == Section.CURRENT } +
        next.sortedWith(compareBy<Episode> { it.availability == Availability.WAITING }
            .then(byKey).thenBy { it.publishedMs }.thenBy { it.videoId })
}

fun List<Episode>.adjacentPlayable(forward: Boolean, order: Order): Episode? {
    val playable = ordered(order).filter {
        it.audioUri != null && it.availability != Availability.WAITING
    }
    return if (forward) playable.firstOrNull { it.section == Section.NEXT }
    else playable.lastOrNull { it.section == Section.HISTORY }
}

fun List<Episode>.select(id: String): List<Episode> {
    val selected = single { it.videoId == id }
    require(selected.audioUri != null && all { it.accountId == selected.accountId })
    return map {
        when {
            it.videoId == id -> it.copy(section = Section.CURRENT)
            it.section == Section.CURRENT -> it.copy(section = Section.NEXT)
            else -> it
        }
    }
}

fun Episode.toHistory(now: Long, finished: Boolean) = copy(
    section = Section.HISTORY, heardMs = now, positionMs = if (finished) 0 else positionMs
)

@Dao
interface QueueDao {
    @Query("SELECT * FROM Episode WHERE accountId = :account")
    suspend fun read(account: String): List<Episode>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(rows: List<Episode>)

    @Delete
    suspend fun remove(rows: List<Episode>)

    @Upsert
    suspend fun upsert(rows: List<Episode>)

    @Update
    suspend fun update(rows: List<Episode>)

    @Query("UPDATE Episode SET audioUri = :uri WHERE accountId = :account AND videoId = :video")
    suspend fun setAudio(account: String, video: String, uri: String?)

    @Query("UPDATE Episode SET positionMs = :position WHERE accountId = :account AND videoId = :video")
    suspend fun save(account: String, video: String, position: Long)
}

@Database(entities = [Episode::class], version = 1, exportSchema = false)
abstract class Library : RoomDatabase() {
    abstract fun queue(): QueueDao
}

fun List<Episode>.afterEnd(order: Order, now: Long, stop: Boolean): List<Episode> {
    val result = map { if (it.section == Section.CURRENT) it.toHistory(now, true) else it }
    if (stop) return result
    val next = result.ordered(order).firstOrNull {
        it.section == Section.NEXT && it.audioUri != null && it.availability != Availability.WAITING
    }
    return if (next == null) result else result.select(next.videoId)
}
