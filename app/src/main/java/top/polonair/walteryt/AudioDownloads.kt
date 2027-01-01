package top.polonair.walteryt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import java.io.File
import kotlinx.coroutines.*

class AudioDownloads(
    private val context: Context,
    private val scope: CoroutineScope,
    private val partial: (Episode, File, Long) -> Unit,
    private val ready: (Episode, String, Boolean) -> Unit,
    private val idle: ((Long?) -> Unit)? = null,
    private val failed: (Episode) -> Unit
) {
    private var closed = false
    private val manager = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
    private val notices = requireNotNull(context.getSystemService(NotificationManager::class.java))
    private var percent = -1

    private fun progress(item: Episode, value: Int, speed: Long) {
        status = "Загрузка $value% · $speed КиБ/с · ${item.title}"
        if (value == percent || !notices.areNotificationsEnabled()) return
        percent = value
        notices.createNotificationChannel(NotificationChannel("downloads", "Загрузка аудио", NotificationManager.IMPORTANCE_LOW))
        notices.notify(201, Notification.Builder(context, "downloads")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(item.title).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100, value, false).build())
    }

    private fun clearProgress() {
        percent = -1
        notices.cancel(201)
    }

    private val transfers = Transfers()
    private var running: Job? = null
    private var active: Episode? = null
    private var manual: Episode? = null
    private var consent = false
    private var ordered = emptyList<Episode>()
    private var window = AudioWindow()
    private val limits = context.getSharedPreferences("audio-pacing", Context.MODE_PRIVATE)
    internal val intervalMinutes: Int
        get() = limits.getInt("intervalMinutes", DEFAULT_INTERVAL).takeIf { it in downloadIntervals } ?: DEFAULT_INTERVAL

    internal fun changeInterval(minutes: Int) {
        require(minutes in downloadIntervals)
        val finished = limits.getLong("finishedAt", 0)
        val edit = limits.edit().putInt("intervalMinutes", minutes)
        if (finished > 0) edit.putLong("auto", nextAutomaticStart(finished, minutes))
        edit.apply()
        schedule()
    }

    private var wakeup: Job? = null
    private var wakeAt = 0L

    private fun itemKey(item: Episode) = "item.${item.accountId}.${item.videoId}"

    private fun networkWait() = if (manager.activeNetwork?.networkHandle == limits.getLong("failedNetwork", -1))
        limits.getLong("networkUntil", 0) else 0L

    private fun earliest(item: Episode, manual: Boolean): Long {
        if (BuildConfig.DEBUG && idle == null) return 0
        return deadline(limits.getLong("global", 0), limits.getLong(itemKey(item), 0),
            maxOf(limits.getLong("auto", 0), networkWait()), manual)
    }

    private fun clock(time: Long) = java.text.SimpleDateFormat("dd.MM HH:mm:ss", java.util.Locale.ROOT)
        .format(java.util.Date(time))

    private fun waitFor(time: Long) {
        if (time == wakeAt && wakeup?.isActive == true) return
        wakeup?.cancel()
        wakeAt = time
        wakeup = scope.launch {
            delay((time - System.currentTimeMillis()).coerceAtLeast(1))
            wakeAt = 0
            schedule()
        }
    }

    private fun record(item: Episode, error: Exception) {
        if (BuildConfig.DEBUG && idle == null) return
        val now = System.currentTimeMillis()
        val problem = error as? AudioProblem ?: AudioProblem("Ошибка загрузки")
        val pause = refusalPause(problem, now, intervalMinutes)
        val challenge = problem.kind == Refusal.CHALLENGE
        val reason = if (challenge) "YouTube требует проверки"
            else "Отложен выпуск «${item.title.take(32)}» · $status"
        limits.edit().putLong(itemKey(item), pause.item)
            .putLong("global", maxOf(pause.global, limits.getLong("global", 0)))
            .putLong("finishedAt", now).putLong("auto", pause.automatic)
            .putString("reason", reason)
            .apply()
    }
    private var policy = NetworkMode.WIFI
    private var lastNetwork: Network? = null
    private var networkBlocked = false
    private val listener = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) = refresh()
        override fun onAvailable(network: Network) = refresh()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
        private fun refresh() {
            scope.launch {
                val current = manager.activeNetwork
                if (current != lastNetwork) {
                    networkBlocked = false
                    lastNetwork = current
                }
                schedule()
            }
        }
    }

    private val sessionListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in setOf("expired", "channel", "session", "playerAuth")) {
            if (idle != null) {
                close()
                idle.invoke(null)
                return@OnSharedPreferenceChangeListener
            }
            running?.cancel()
            active = null
            clearProgress()
            manual = null
            consent = false
            schedule()
        }
    }

    init {
        if (!BuildConfig.DEBUG && !limits.getBoolean("perItemLogin", false)) {
            val edit = limits.edit().putBoolean("perItemLogin", true)
            if (legacyLoginPause(limits.getString("reason", "").orEmpty())) {
                edit.remove("global").remove("auto").remove("reason").remove("logins")
            }
            edit.apply()
        }
        if (!BuildConfig.DEBUG && !limits.getBoolean("minuteAfterFinish", false)) {
            val next = migrateAutomaticStart(limits.getLong("auto", 0), System.currentTimeMillis())
            limits.edit().remove("logins").putLong("auto", next).putBoolean("minuteAfterFinish", true).apply()
        }
        // Preview.20–22 stored a queue-wide delay after repeated challenges.
        if (limits.contains("lastChallenge")) {
            val last = limits.getLong("lastChallenge", 0)
            val edit = limits.edit().remove("lastChallenge")
            if (limits.getLong("auto", 0) == last + 30 * MINUTE) {
                edit.putLong("finishedAt", last).putLong("auto", nextAutomaticStart(last, intervalMinutes))
            }
            edit.apply()
        }
        // Preview.23 stored only the end of its fixed one-minute interval.
        if (!limits.contains("finishedAt") && limits.getLong("auto", 0) > MINUTE) {
            val finished = limits.getLong("auto", 0) - MINUTE
            limits.edit().putLong("finishedAt", finished)
                .putLong("auto", nextAutomaticStart(finished, intervalMinutes)).apply()
        }
        manager.registerDefaultNetworkCallback(listener)
        if (!BuildConfig.DEBUG) context.session.registerOnSharedPreferenceChangeListener(sessionListener)
    }

    fun close() {
        if (closed) return
        closed = true
        manager.unregisterNetworkCallback(listener)
        context.session.unregisterOnSharedPreferenceChangeListener(sessionListener)
        wakeup?.cancel()
        running?.cancel()
        clearProgress()
    }

    private fun connection(): Connection {
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return Connection.NONE
        return if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) Connection.WIFI else Connection.MOBILE
    }

    fun permission(allowedOnce: Boolean) = policy.permission(connection(), true, allowedOnce)

    fun request(item: Episode, allowedOnce: Boolean) {
        if (permission(allowedOnce) != Permission.ALLOWED || !canResolve(item)) return
        val until = earliest(item, true)
        if (until > System.currentTimeMillis() && active?.videoId != item.videoId) {
            val text = "Повтор после ${clock(until)} · можно открыть в YouTube долгим нажатием"
            android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        networkBlocked = false
        manual = item
        consent = allowedOnce
        schedule()
    }

    fun cancelSelection() {
        manual = null
        consent = false
        schedule()
    }

    fun update(rows: List<Episode>, network: NetworkMode, budget: AudioWindow) {
        ordered = rows
        window = budget
        policy = network
        schedule()
    }

    var status = ""
        private set

    private fun validate(file: File, item: Episode) {
        val reader = android.media.MediaMetadataRetriever()
        try {
            reader.setDataSource(file.path)
            val actual = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            if (actual == null || actual <= 0 || kotlin.math.abs(actual - item.durationMs) > maxOf(3000L, item.durationMs / 100))
                throw AudioProblem("Длительность аудио не совпадает с выпуском")
        } catch (_: RuntimeException) {
            throw AudioProblem("Не удалось прочитать аудиофайл")
        } finally { reader.release() }
    }

    private fun allowed(item: Episode) = BuildConfig.DEBUG ||
        (!context.session.getBoolean("expired", false) && context.session.getString("channel", null) == item.accountId)

    private fun schedule() {
        if (closed || !scope.isActive) return
        val network = connection()
        val now = System.currentTimeMillis()
        val selected = manual?.takeIf { allowed(it) && policy.permission(network, true, consent) == Permission.ALLOWED }
        val paused = !BuildConfig.DEBUG && context.session.getBoolean("playerAuth", false) &&
            context.session.getBoolean("playerPaused", false)
        val candidates = when {
            networkBlocked -> emptyList()
            selected != null -> listOf(selected)
            paused -> emptyList()
            policy.permission(network, false, false) == Permission.ALLOWED ->
                window.downloads(ordered) { item ->
                    (!BuildConfig.DEBUG || idle != null) && limits.getLong(itemKey(item), 0) > now
                }.filter { allowed(it) && canResolve(it) }
            else -> emptyList()
        }
        val wanted = candidates.firstOrNull {
            it.videoId == active?.videoId || earliest(it, selected != null) <= now
        }
        if (wanted != null && active?.videoId == wanted.videoId && running?.isActive == true) return
        running?.cancel()
        if (active != null && wanted == null) status = "Загрузка приостановлена"
        if (active != null) clearProgress()
        active = wanted
        if (wanted == null) {
            val next = candidates.minOfOrNull { earliest(it, selected != null) }
            if (idle != null) {
                idle.invoke(next)
                return
            }
            if (next != null) {
                val reason = limits.getString("reason", "").orEmpty()
                val action = if (candidates.any { limits.getLong(itemKey(it), 0) <= now })
                    "Следующий выпуск" else "Повтор"
                status = if (networkWait() >= next)
                    "${limits.getString("networkReason", "Ошибка сети")} · повтор после ${clock(next)}"
                else if (reason == "YouTube требует проверки") "$reason · автозагрузка после ${clock(next)}"
                    else listOf(reason, "$action после ${clock(next)}").filter { it.isNotBlank() }.joinToString(" · ")
                waitFor(next)
            } else {
                wakeup?.cancel()
                if (paused) status = context.session.getString("playerError", null).orEmpty()
            }
            return
        }
        wakeup?.cancel()
        if (!BuildConfig.DEBUG || idle != null) limits.edit().putLong("global", now + 5000L).apply()
        val directory = File(context.filesDir, "audio/" + Uri.encode(wanted.accountId))
        val target = File(directory, Uri.encode(wanted.videoId) + ".audio")
        running = scope.launch {
            var started = false
            val mode = if (selected == null) "auto" else "manual"
            val auth = if (context.session.getBoolean("playerAuth", false)) "account" else "guest"
            val route = manager.activeNetwork
            val caps = manager.getNetworkCapabilities(route)
            val tag = "$mode $auth $network ${wanted.videoId.hashCode().toUInt().toString(16)}"
            fun log(event: String) = DownloadLog.add(context, "$tag $event")
            var site = "Плеер · www.youtube.com"
            fun retry(issue: NetworkIssue, seconds: Int) {
                log("retry ${issue.name} ${seconds}s")
                status = "$site · ${issue.label}. Повтор через $seconds с"
            }
            try {
                val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val vpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                val privateDns = route?.let { manager.getLinkProperties(it)?.isPrivateDnsActive }
                log("start interval=${intervalMinutes}m validated=$validated vpn=$vpn privateDns=$privateDns")
                status = "Ищем аудио · ${wanted.title}"
                val source = retryConnection(::retry) {
                    withContext(Dispatchers.IO) {
                        EpisodeArtworkCache.resolving.incrementAndGet()
                        try {
                            sourceFor(wanted, context) ?: throw AudioProblem("Источник недоступен")
                        } finally {
                            EpisodeArtworkCache.resolving.decrementAndGet()
                        }
                    }
                }
                ensureActive()
                if (!BuildConfig.DEBUG && context.session.contains("playerError"))
                    context.session.edit().remove("playerError").remove("playerPaused").apply()
                site = "Аудио · ${source.url.host}"
                ensureActive()
                val began = android.os.SystemClock.elapsedRealtime()
                var firstOffset = -1L
                var lastUpdate = 0L
                var reachedPlayback = false
                transfers.download(source, target, { validate(it, wanted) }, { issue, wait ->
                    withContext(Dispatchers.Main.immediate) { retry(issue, wait) }
                }) { offset ->
                    val time = android.os.SystemClock.elapsedRealtime()
                    if (firstOffset < 0) firstOffset = offset
                    val threshold = !reachedPlayback && offset >= 65536
                    if (!threshold && time - lastUpdate < 500 && offset < source.length) return@download
                    if (threshold) reachedPlayback = true
                    lastUpdate = time
                    val speed = (offset - firstOffset) * 1000 / (time - began).coerceAtLeast(1) / 1024
                    scope.launch {
                        if (!closed && active == wanted && running?.isActive == true)
                            progress(wanted, (offset * 100 / source.length).toInt(), speed)
                    }
                    if (offset >= 65536) {
                        scope.launch(Dispatchers.Main.immediate) {
                            if (!started && manual?.videoId == wanted.videoId && active == wanted) {
                                started = true
                                partial(wanted, target, source.length)
                            }
                        }
                    }
                }
                ensureActive()
                clearProgress()
                if (!BuildConfig.DEBUG && !context.session.getBoolean("playerAuth", false))
                    PublicAudio.resolver.confirmed(source)
                val requested = manual?.videoId == wanted.videoId
                if (requested) {
                    manual = null
                    consent = false
                }
                val finished = System.currentTimeMillis()
                if (!BuildConfig.DEBUG || idle != null) limits.edit()
                    .putLong("finishedAt", finished)
                    .putLong("auto", nextAutomaticStart(finished, intervalMinutes))
                    .remove("networkUntil").remove("networkFailures").remove("failedNetwork")
                    .remove(itemKey(wanted)).remove("reason").apply()
                active = null
                status = ""
                log("ready bytes=${source.length}")
                ready(wanted, Uri.fromFile(target).toString(), requested && !started)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ensureActive()
                if (!BuildConfig.DEBUG) PublicAudio.resolver.invalidate(wanted)
                val issue = networkIssue(e)
                status = if (issue != null) "$site · ${issue.label}"
                    else (e as? AudioProblem)?.explanation ?: "Ошибка загрузки · ${e.javaClass.simpleName}"
                if (e is SignedPlayerFailure && allowed(wanted) && context.session.getBoolean("playerAuth", false)) {
                    val pause = e.denial.pauseAutomatic
                    if (pause) status += ". Автозагрузка на паузе"
                    context.session.edit().putString("playerError", status).putBoolean("playerPaused", pause).apply()
                }
                active = null
                clearProgress()
                if ((BuildConfig.DEBUG && idle == null) || issue?.retry == false) networkBlocked = true
                else if (issue != null) {
                    val failedRoute = route?.networkHandle ?: -1L
                    val now = System.currentTimeMillis()
                    val failures = if (limits.getLong("failedNetwork", -1) == failedRoute &&
                        limits.getLong("networkUntil", 0) > now - HOUR) limits.getInt("networkFailures", 0) else 0
                    limits.edit().putLong("failedNetwork", failedRoute)
                        .putInt("networkFailures", minOf(2, failures + 1))
                        .putLong("networkUntil", networkRetryAt(now, failures))
                        .putString("networkReason", issue.label).apply()
                } else {
                    limits.edit().remove("failedNetwork").remove("networkFailures").remove("networkUntil").apply()
                    record(wanted, e)
                }
                val problem = e as? AudioProblem
                val stage = when {
                    site.startsWith("Аудио") -> "media"
                    problem?.explanation?.startsWith("Страница") == true -> "page"
                    else -> "player"
                }
                val http = Regex("HTTP [0-9]{3}").find(problem?.explanation.orEmpty())?.value.orEmpty()
                val code = (e as? SignedPlayerFailure)?.denial?.name ?: issue?.name ?: problem?.kind?.name ?: e.javaClass.simpleName
                log("$stage $code $http networkUntil=${networkWait()} auto=${limits.getLong("auto", 0)} global=${limits.getLong("global", 0)} item=${limits.getLong(itemKey(wanted), 0)}")
                if (started) failed(wanted)
                if (manual?.videoId == wanted.videoId) {
                    manual = null
                    consent = false
                    android.widget.Toast.makeText(context, status, android.widget.Toast.LENGTH_LONG).show()
                }
                schedule()
            }
        }
    }
}
