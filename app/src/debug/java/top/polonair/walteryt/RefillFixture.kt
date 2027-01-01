package top.polonair.walteryt

import android.app.Activity
import android.os.Bundle
import androidx.room.Room
import androidx.work.*
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

// Only the emulator runner can enable this fixture through the app-private marker.
class RefillFixture : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (!File(filesDir, "ci-refill").isFile) {
            finish()
            return
        }
        CoroutineScope(Dispatchers.Main).launch {
            val db = Room.databaseBuilder(applicationContext, Library::class.java, "library.db").build()
            val account = "offline-fixture"
            val key = "refill-fixture"
            db.queue().add((4..5).map { Episode(account, "episode-$it", "Test $it", "Radio", it.toLong(), 90000) })
            db.queue().setAudio(account, "episode-4", "file:///missing.audio")
            db.close()
            withContext(Dispatchers.IO) {
                val dir = File(filesDir, "audio/$account").apply { mkdirs() }
                val bytes = assets.open("signal.wav").use { it.readBytes() }
                File(dir, "episode-4.audio.part").writeBytes(bytes.copyOf(32768))
                File(dir, "episode-4.audio.revision").writeText("signal-v1:${bytes.size}")
            }
            session.edit().putString("session", key).putString("channel", account)
                .putLong("catalogAfter", System.currentTimeMillis() + HOUR).apply()
            getSharedPreferences("audio-pacing", MODE_PRIVATE).edit().putInt("intervalMinutes", 5).apply()
            val task = OneTimeWorkRequestBuilder<SubscriptionWorker>()
                .setInputData(workDataOf("session" to key))
                .setInitialDelay(5, TimeUnit.SECONDS).build()
            withContext(Dispatchers.IO) {
                WorkManager.getInstance(applicationContext).enqueue(task).result.get()
            }
            finishAndRemoveTask()
        }
    }
}
