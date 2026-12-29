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
    private val failed: (Episode) -> Unit
) {
    private val manager = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
    private val notices = requireNotNull(context.getSystemService(NotificationManager::class.java))
    private var percent = -1

    private fun progress(item: Episode, value: Int) {
        status = "Загрузка $value% · ${item.title}"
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
    private var plan = emptyList<Episode>()
    private val failures = mutableSetOf<String>()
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
                    failures.clear()
                    networkBlocked = false
                    lastNetwork = current
                }
                schedule()
            }
        }
    }

    private val sessionListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "expired" || key == "channel") schedule()
    }

    init {
        manager.registerDefaultNetworkCallback(listener)
        if (!BuildConfig.DEBUG) context.session.registerOnSharedPreferenceChangeListener(sessionListener)
    }

    fun close() {
        manager.unregisterNetworkCallback(listener)
        context.session.unregisterOnSharedPreferenceChangeListener(sessionListener)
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
        networkBlocked = false
        manual = item
        consent = allowedOnce
        failures.remove(item.videoId)
        schedule()
    }

    fun cancelSelection() {
        manual = null
        consent = false
        schedule()
    }

    fun update(items: List<Episode>, network: NetworkMode) {
        plan = items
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
        val network = connection()
        val wanted = when {
            networkBlocked -> null
            manual == null && failures.size >= 5 -> null
            manual?.let { !allowed(it) } == true -> null
            manual != null && policy.permission(network, true, consent) == Permission.ALLOWED -> manual
            policy.permission(network, false, false) == Permission.ALLOWED ->
                plan.firstOrNull { it.videoId !in failures && allowed(it) && canResolve(it) }
            else -> null
        }
        if (active?.videoId == wanted?.videoId && running?.isActive == true) return
        running?.cancel()
        if (active != null && wanted == null) status = "Загрузка приостановлена"
        clearProgress()
        active = wanted ?: run { active = null; return }
        val directory = File(context.filesDir, "audio/" + Uri.encode(wanted.accountId))
        val target = File(directory, Uri.encode(wanted.videoId) + ".audio")
        running = scope.launch {
            var started = false
            var site = "Плеер · www.youtube.com"
            fun retry(issue: NetworkIssue, seconds: Int) {
                status = "$site · ${issue.label}. Повтор через $seconds с"
            }
            try {
                status = "Ищем аудио · ${wanted.title}"
                val source = retryConnection(::retry) {
                    withContext(Dispatchers.IO) {
                        sourceFor(wanted) ?: throw AudioProblem("Источник недоступен")
                    }
                }
                site = "Аудио · ${source.url.host}"
                ensureActive()
                transfers.download(source, target, { validate(it, wanted) }, { issue, wait ->
                    withContext(Dispatchers.Main.immediate) { retry(issue, wait) }
                }) { offset ->
                    scope.launch {
                        if (active == wanted && running?.isActive == true)
                            progress(wanted, (offset * 20 / source.length).toInt() * 5)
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
                val selected = manual?.videoId == wanted.videoId
                if (selected) {
                    manual = null
                    consent = false
                }
                failures.remove(wanted.videoId)
                active = null
                plan = plan.filterNot { it.videoId == wanted.videoId }
                status = ""
                ready(wanted, Uri.fromFile(target).toString(), selected && !started)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ensureActive()
                val issue = networkIssue(e)
                status = if (issue != null) "$site · ${issue.label}. Нажмите выпуск для повтора."
                    else (e as? AudioProblem)?.explanation ?: "Ошибка загрузки · ${e.javaClass.simpleName}"
                active = null
                if (issue != null) networkBlocked = true else failures.add(wanted.videoId)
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
