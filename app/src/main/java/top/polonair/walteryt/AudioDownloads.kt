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
import java.io.IOException
import kotlinx.coroutines.*

class AudioDownloads(
    private val context: Context,
    private val scope: CoroutineScope,
    private val partial: (Episode, File, Long) -> Unit,
    private val ready: (Episode, String, Boolean) -> Unit
) {
    private val manager = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
    private val notices = requireNotNull(context.getSystemService(NotificationManager::class.java))
    private var percent = -1

    private fun progress(item: Episode, value: Int) {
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
    private val listener = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) = refresh()
        override fun onAvailable(network: Network) = refresh()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
        private fun refresh() {
            scope.launch {
                failures.clear()
                schedule()
            }
        }
    }

    init { manager.registerDefaultNetworkCallback(listener) }

    fun close() {
        manager.unregisterNetworkCallback(listener)
        running?.cancel()
        clearProgress()
    }

    private fun connection(): Connection {
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return Connection.NONE
        return if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) Connection.WIFI else Connection.MOBILE
    }

    fun permission(allowedOnce: Boolean) = policy.permission(connection(), true, allowedOnce)

    fun request(item: Episode, allowedOnce: Boolean) {
        if (permission(allowedOnce) != Permission.ALLOWED || sourceFor(item) == null) return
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

    private fun schedule() {
        val network = connection()
        val wanted = when {
            manual != null && policy.permission(network, true, consent) == Permission.ALLOWED -> manual
            policy.permission(network, false, false) == Permission.ALLOWED ->
                plan.firstOrNull { it.videoId !in failures && sourceFor(it) != null }
            else -> null
        }
        if (active?.videoId == wanted?.videoId && running?.isActive == true) return
        running?.cancel()
        clearProgress()
        active = wanted ?: run { active = null; return }
        val source = sourceFor(wanted) ?: return
        val directory = File(context.filesDir, "audio/" + Uri.encode(wanted.accountId))
        val target = File(directory, Uri.encode(wanted.videoId) + ".audio")
        running = scope.launch {
            var started = false
            try {
                if (!target.exists() || target.length() != source.length) transfers.download(source, target) { offset ->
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
                active = null
                plan = plan.filterNot { it.videoId == wanted.videoId }
                ready(wanted, Uri.fromFile(target).toString(), selected && !started)
            } catch (_: IOException) {
                ensureActive()
                active = null
                failures.add(wanted.videoId)
                if (manual?.videoId == wanted.videoId) {
                    manual = null
                    consent = false
                    android.widget.Toast.makeText(context, "Загрузка прервана", android.widget.Toast.LENGTH_SHORT).show()
                }
                schedule()
            }
        }
    }
}
