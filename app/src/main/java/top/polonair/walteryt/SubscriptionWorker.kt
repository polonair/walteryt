package top.polonair.walteryt

import android.content.Context
import androidx.room.Room
import androidx.work.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import java.time.LocalDate
import java.util.concurrent.TimeUnit

val intervals = listOf(15, 30, 60, 180, 360, 720, 1440)
val Context.session get() = getSharedPreferences("youtube", Context.MODE_PRIVATE)

fun authorization(email: String) = AuthorizationRequest.builder()
    .setAccount(android.accounts.Account(email, "com.google"))
    .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/youtube.readonly")))
    .build()

fun Context.scheduleSync(immediate: Boolean) {
    val key = session.getString("session", null) ?: return
    val minutes = session.getInt("minutes", 60).toLong()
    val work = PeriodicWorkRequestBuilder<SubscriptionWorker>(minutes, TimeUnit.MINUTES)
        .setInputData(workDataOf("session" to key))
        .setInitialDelay(if (immediate) 0L else minutes, TimeUnit.MINUTES)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .build()
    WorkManager.getInstance(this).enqueueUniquePeriodicWork("subscriptions", ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, work)
}

class SubscriptionWorker(private val app: Context, params: WorkerParameters) : CoroutineWorker(app, params) {
    override suspend fun doWork(): Result {
        val key = inputData.getString("session") ?: return Result.success()
        val result = sync(key)
        currentCoroutineContext().ensureActive()
        if (!isStopped) withContext(Dispatchers.IO) { app.requestRefill(key)?.result?.get() }
        return result
    }

    private suspend fun sync(key: String): Result = withContext(Dispatchers.IO) {
        val prefs = app.session
        fun checkSession() {
            if (isStopped || key != prefs.getString("session", null)) throw CancellationException()
        }
        fun status(text: String, expired: Boolean = false) {
            synchronized(prefs) {
                checkSession()
                prefs.edit().putString("status", text).putBoolean("expired", expired).apply()
            }
        }
        checkSession()
        if (prefs.getBoolean("expired", false)) return@withContext Result.success()
        fun pauseCatalog(until: Long) {
            val time = java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.ROOT).format(java.util.Date(until))
            status("Лимит YouTube API · обновление по расписанию после $time")
        }
        val resume = prefs.getLong("catalogAfter", 0)
        if (resume > System.currentTimeMillis()) {
            pauseCatalog(resume)
            return@withContext Result.success()
        }
        val email = prefs.getString("email", null) ?: return@withContext Result.success()
        var stage = "Google"
        val endpoint = CatalogEndpoint()
        try {
            status("Получаем подписки…")
            val auth = Identity.getAuthorizationClient(app).authorize(authorization(email)).await()
            val token = auth.accessToken
            if (auth.hasResolution() || token.isNullOrEmpty()) {
                status("Требуется повторный вход", true)
                return@withContext Result.success()
            }
            val api = YouTube { path, params -> checkSession(); stage = path; youtubeRequest(token, path, params, endpoint) }
            val (owner, title) = api.owner()
            synchronized(prefs) {
                checkSession()
                if (prefs.getString("channel", owner.id) != owner.id) throw ApiFailure(401, "channelChanged")
                prefs.edit().putString("channel", owner.id).putString("title", title).apply()
            }
            val channels = api.subscriptions()
            status("Подписок: ${channels.size}. Получаем публикации…")
            val policy = ScanPolicy(LocalDate.parse(prefs.getString("since", LocalDate.now().minusDays(7).toString())!!))
            val db = Room.databaseBuilder(app, Library::class.java, "library.db").build()
            try {
                val waiting = db.queue().read(owner.id).filter { it.availability == Availability.WAITING }.map { it.videoId }
                var skipped = 0
                var count = db.queue().read(owner.id).size
                for (step in api.scan(owner, channels, policy, waiting)) {
                    checkSession()
                    skipped = step.skipped
                    if (step.events.isNotEmpty()) {
                        stage = "локальная база"
                        db.mergeCatalog(owner, step.events, policy)
                        count = db.queue().read(owner.id).size
                        synchronized(prefs) {
                            checkSession()
                            prefs.edit().putLong("revision", System.currentTimeMillis()).apply()
                        }
                    }
                    status("Проверено каналов: ${step.checked} из ${channels.size} · Выпусков: $count")
                }
                status("Подписок: ${channels.size} · В библиотеке: $count" +
                    if (skipped > 0) " · Пропущено каналов: $skipped" else "")
            } finally { db.close() }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiFailure) {
            when {
                e.status == 401 -> status("Требуется повторный вход", true)
                e.reason == "noChannel" -> status("У аккаунта нет канала YouTube")
                e.status == 429 || e.until > 0 || e.reason in setOf("rateLimitExceeded", "userRateLimitExceeded", "quotaExceeded", "dailyLimitExceeded") -> {
                    val now = System.currentTimeMillis()
                    val until = maxOf(now + HOUR, e.until)
                    prefs.edit().putLong("catalogAfter", until).apply()
                    pauseCatalog(until)
                }
                else -> status("YouTube · $stage · HTTP ${e.status} ${e.reason.take(60)}")
            }
            Result.success()
        } catch (e: com.google.android.gms.common.api.ApiException) {
            if (e.statusCode == 7) status("Нет связи с Google") else status("Повторите вход в Google (${e.statusCode})", true)
            Result.success()
        } catch (e: Exception) {
            val issue = networkIssue(e)
            val site = if (stage == "Google") stage else "$stage · ${endpoint.host}"
            val message = if (issue == null) "Сбой · $stage · ${e.javaClass.simpleName}" else "$site · ${issue.label}"
            if (issue?.retry == true && runAttemptCount < 2) {
                status("$message. Повторим в фоне.")
                Result.retry()
            } else {
                status("$message. Повторим по расписанию.")
                Result.success()
            }
        }
    }
}
