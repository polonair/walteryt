package top.polonair.walteryt

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.room.withTransaction
import java.io.File
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Transfers atomically renames a validated .part file before Room records its URI.
// Reconcile the small set of final files if the process died between these steps.
internal suspend fun Library.readReserve(context: Context, account: String): List<Episode> = withTransaction {
    val directory = File(context.filesDir, "audio/" + Uri.encode(account))
    val files = directory.listFiles()?.filter { it.name.endsWith(".audio") && it.isFile && it.length() > 0 }
        ?.associateBy { it.name } ?: emptyMap()
    val dao = queue()
    dao.read(account).map { row ->
        if (row.audioUri != null && !row.audioUri.startsWith("file:")) return@map row
        val file = files[Uri.encode(row.videoId) + ".audio"]
        val uri = file?.let { Uri.fromFile(it).toString() }
        if (uri == row.audioUri) row else {
            dao.setAudio(account, row.videoId, uri)
            row.copy(audioUri = uri)
        }
    }
}

internal const val REFILL_TAG = "audio-refill"

private fun Context.validRefill(key: String, account: String) =
    session.getString("session", null) == key && session.getString("channel", null) == account &&
        !session.getBoolean("expired", false)

internal fun Context.requestRefill(key: String, due: Long = 0L): Operation? {
    val account = session.getString("channel", null) ?: return null
    if (!validRefill(key, account)) return null
    val job = OneTimeWorkRequestBuilder<RefillWorker>()
        .setInputData(workDataOf("session" to key, "account" to account))
        .addTag(REFILL_TAG)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setInitialDelay((due - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
        .build()
    // Repeated syncs coalesce. A future deadline never prevents an earlier catalog check.
    return WorkManager.getInstance(this).enqueueUniqueWork(
        "$REFILL_TAG.$key.$due", ExistingWorkPolicy.KEEP, job)
}

// Both owners run on the main dispatcher. The service takes priority over a headless transfer.
internal object RefillCoordinator {
    private var service: PlaybackService? = null
    var stopBackground: (() -> Unit)? = null
    val workers = Mutex()

    fun attach(player: PlaybackService) {
        service = player
        stopBackground?.invoke()
    }

    fun detach(player: PlaybackService) {
        if (service !== player) return
        service = null
        if (BuildConfig.DEBUG || player.mode == NetworkMode.MANUAL ||
            player.window.downloads(player.rows.ordered(player.order)).isEmpty()) return
        player.applicationContext.session.getString("session", null)?.let { player.requestRefill(it) }
    }

    fun handledByPlayer(): Boolean {
        val player = service ?: return false
        player.reloadCatalog()
        return true
    }
}

private data class Outcome(val next: Long? = null, val item: Episode? = null, val uri: String? = null)

class RefillWorker(private val app: Context, params: WorkerParameters) : CoroutineWorker(app, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Main.immediate) {
        val key = inputData.getString("session") ?: return@withContext Result.success()
        val account = inputData.getString("account") ?: return@withContext Result.success()
        fun valid() = !isStopped && app.validRefill(key, account)
        RefillCoordinator.workers.withLock {
            if (!valid() || RefillCoordinator.handledByPlayer()) return@withLock Result.success()
            val prefs = app.getSharedPreferences("queue", Context.MODE_PRIVATE)
            val mode = NetworkMode.entries.firstOrNull { it.name == prefs.getString("$account.network", null) }
                ?: NetworkMode.WIFI
            if (mode == NetworkMode.MANUAL) return@withLock Result.success()
            val order = Order.entries.firstOrNull { it.name == prefs.getString(account, null) } ?: Order.SHORTEST
            val window = AudioWindow(prefs.getInt("$account.aheadHours", 3))
            val db = Room.databaseBuilder(app, Library::class.java, "library.db").build()
            try {
                val dao = db.queue()
                val rows = db.readReserve(app, account).ordered(order)
                if (!valid() || RefillCoordinator.handledByPlayer()) return@withLock Result.success()
                if (window.downloads(rows).isEmpty()) return@withLock Result.success()
                val outcome = withTimeoutOrNull(8 * MINUTE) { attempt(rows, mode, window) }
                    ?: return@withLock Result.retry()
                if (!valid()) return@withLock Result.success()
                var next = outcome.next
                val item = outcome.item
                if (item != null) {
                    dao.setAudio(account, item.videoId, outcome.uri)
                    if (RefillCoordinator.handledByPlayer()) return@withLock Result.success()
                    val refreshed = dao.read(account).ordered(order)
                    if (window.downloads(refreshed).any { canResolve(it) }) {
                        next = app.getSharedPreferences("audio-pacing", Context.MODE_PRIVATE).getLong("auto", 0)
                    }
                }
                if (next == null && item == null && valid() &&
                    !app.session.getBoolean("playerPaused", false) && !RefillCoordinator.handledByPlayer()) {
                    // A connected network may not match the Wi-Fi policy yet.
                    return@withLock Result.retry()
                }
                if (next != null && valid()) withContext(Dispatchers.IO) {
                    app.requestRefill(key, next)?.result?.get()
                }
                Result.success()
            } finally {
                db.close()
            }
        }
    }

    private suspend fun attempt(rows: List<Episode>, mode: NetworkMode, window: AudioWindow) = coroutineScope {
        val done = CompletableDeferred<Outcome>()
        val downloads = AudioDownloads(app, this, { _, _, _ -> },
            { item, uri, _ -> done.complete(Outcome(item = item, uri = uri)) },
            { due -> done.complete(Outcome(next = due)) }, {})
        RefillCoordinator.stopBackground = {
            downloads.close()
            done.complete(Outcome())
        }
        try {
            downloads.update(rows, mode, window)
            done.await()
        } finally {
            RefillCoordinator.stopBackground = null
            downloads.close()
        }
    }
}
