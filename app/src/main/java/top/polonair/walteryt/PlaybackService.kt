package top.polonair.walteryt

import android.app.PendingIntent
import android.content.Intent
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteException
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.room.Room
import kotlinx.coroutines.*

class PlaybackService : MediaSessionService() {
    inner class Local : Binder() { val service get() = this@PlaybackService }
    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == "local") Local() else super.onBind(intent)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var db: Library
    private lateinit var session: MediaSession
    private val artwork by lazy { SessionArtwork(applicationContext) }

    private suspend fun <T> retryDatabaseContention(operation: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return operation()
            } catch (error: SQLiteException) {
                if (error !is SQLiteDatabaseLockedException || attempt >= 5) throw error
                delay(100L * (1 shl attempt))
                attempt++
            }
        }
    }

    private fun metadata(item: Episode) = MediaMetadata.Builder()
        .setTitle(item.title).setArtist(item.channel).setArtworkUri(artwork.uri(item)).build()
    private lateinit var engine: ExoPlayer
    private val prefs by lazy { getSharedPreferences("queue", MODE_PRIVATE) }
    private var user = ""
    var mode = NetworkMode.WIFI
        private set
    lateinit var downloads: AudioDownloads
        private set

    fun network(value: NetworkMode) {
        mode = value
        prefs.edit().putString("$user.network", value.name).apply()
        replan()
        changed?.invoke()
    }

    // Next after Previous should retrace the same path, even after a restart.
    private var returned = emptyList<String>()
    fun orderedRows() = rows.ordered(order, returned)

    private fun rememberReturned(ids: List<String>) {
        if (ids == returned) return
        returned = ids
        prefs.edit().putString("$user.returned", ids.joinToString(",")).apply()
    }

    private fun replan() {
        downloads.update(orderedRows(), mode, window)
    }

    private fun startPartial(item: Episode, file: java.io.File, length: Long) {
        savePosition()
        rows = rows.map {
            when {
                it.videoId == item.videoId -> it.copy(section = Section.CURRENT)
                it.section == Section.CURRENT -> it.copy(section = Section.NEXT)
                else -> it
            }
        }
        rememberReturned(emptyList())
        val snapshot = rows
        scope.launch { db.queue().update(snapshot) }
        pausedAt = null
        val media = MediaItem.Builder().setMediaId(item.videoId).setUri(android.net.Uri.fromFile(file))
            .setMediaMetadata(metadata(item)).build()
        val source = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
            androidx.media3.datasource.DataSource.Factory { GrowingAudio(file, length) }
        ).createMediaSource(media)
        engine.setMediaSource(source, item.positionMs)
        engine.setPlaybackSpeed(options.speedTenths / 10f)
        engine.prepare()
        engine.play()
        changed?.invoke()
    }

    private fun downloaded(item: Episode, uri: String, start: Boolean) {
        rows = rows.map { if (it.videoId == item.videoId) it.copy(audioUri = uri) else it }
        val updated = rows.singleOrNull { it.videoId == item.videoId } ?: return
        scope.launch { db.queue().setAudio(updated.accountId, updated.videoId, uri) }
        if (start || (updated.section == Section.CURRENT && engine.currentMediaItem == null)) select(updated.videoId)
        replan()
        changed?.invoke()
    }
    var rows = emptyList<Episode>()
        private set
    val current get() = rows.singleOrNull { it.section == Section.CURRENT }
    var order = Order.SHORTEST
        private set
    var options = PlaybackOptions()
        private set
    var window = AudioWindow()
        private set
    val timer = SleepTimer()
    val position get() = engine.currentPosition
    val playing get() = engine.playWhenReady
    val hasMedia get() = engine.currentMediaItem != null
    var changed: (() -> Unit)? = null
    private var pausedAt: Long? = null
    private var lastSave = 0L

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(androidx.media3.session.DefaultMediaNotificationProvider(this).apply {
            setSmallIcon(R.drawable.walter_equalizer)
        })
        RefillCoordinator.attach(this)
        db = Room.databaseBuilder(applicationContext, Library::class.java, "library.db").build()
        downloads = AudioDownloads(this, scope, ::startPartial, ::downloaded) { item ->
            if (current?.videoId == item.videoId) {
                savePosition()
                engine.pause()
                engine.clearMediaItems()
                changed?.invoke()
            }
        }
        engine = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, QueueActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, Controls(engine))
            .setBitmapLoader(androidx.media3.session.CacheBitmapLoader(artwork))
            .setSessionActivity(open).build()
        // QueueActivity binds locally, so no MediaController invokes onGetSession for us.
        addSession(session)
        engine.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && current != null) {
                    val stop = timer.consume(SystemClock.elapsedRealtime(), true)
                    change(rows.afterEnd(order, System.currentTimeMillis(), stop, returned))
                }
            }

            override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
                if (!ready && current != null && engine.playbackState != Player.STATE_ENDED) {
                    pausedAt = SystemClock.elapsedRealtime()
                    savePosition()
                }
            }
        })
        if (!BuildConfig.DEBUG) applicationContext.session.registerOnSharedPreferenceChangeListener(channelListener)
        initializeCatalog()
        scope.launch {
            while (isActive) {
                delay(500)
                val now = SystemClock.elapsedRealtime()
                if (timer.consume(now, false)) {
                    engine.pause()
                    changed?.invoke()
                }
                if (engine.isPlaying && now - lastSave >= 3000) {
                    replan()
                    lastSave = now
                    savePosition()
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        if (controllerInfo.isTrusted || controllerInfo.packageName == packageName) session else null

    private fun load(item: Episode, start: Boolean) {
        pausedAt = null
        val media = MediaItem.Builder().setMediaId(item.videoId).setUri(requireNotNull(item.audioUri))
            .setMediaMetadata(metadata(item)).build()
        engine.setMediaItem(media, item.positionMs)
        engine.setPlaybackSpeed(options.speedTenths / 10f)
        engine.prepare()
        engine.playWhenReady = start
    }

    private fun savePosition() {
        val item = current ?: return
        if (engine.currentMediaItem == null) return
        val ms = position.coerceIn(0, item.durationMs)
        rows = rows.map { if (it == item) item.copy(positionMs = ms) else it }
        scope.launch { db.queue().save(item.accountId, item.videoId, ms) }
    }

    private fun change(next: List<Episode>) {
        rows = next
        rememberReturned(returned.filter { id -> next.any { it.videoId == id && it.section == Section.NEXT } })
        scope.launch { db.queue().update(next) }
        val active = current
        cleanHistory()
        replan()
        if (active == null) {
            engine.pause()
            engine.clearMediaItems()
        } else load(active, true)
        changed?.invoke()
    }

    fun select(id: String) {
        downloads.cancelSelection()
        savePosition()
        rememberReturned(emptyList())
        change(rows.select(id))
    }

    fun archive(id: String) {
        val found = rows.singleOrNull { it.videoId == id && it.section == Section.NEXT } ?: return
        rememberReturned(returned - id)
        val heard = found.toHistory(System.currentTimeMillis(), false)
        rows = rows.map { if (it == found) heard else it }
        scope.launch { db.queue().update(listOf(heard)) }
        cleanHistory()
        replan()
        changed?.invoke()
    }

    private var refreshJob: Job? = null

    private val channelListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "channel") reloadCatalog()
    }

    private fun initializeCatalog() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val account: Account? = retryDatabaseContention { prepareCatalog(db, this@PlaybackService) }
            if (account != null) {
                val initial = retryDatabaseContention { db.readReserve(this@PlaybackService, account.id) }
                ensureActive()
                user = account.id
                rows = initial
                val upcoming = initial.filter { it.section == Section.NEXT }.map { it.videoId }.toSet()
                returned = prefs.getString("$user.returned", null).orEmpty().split(',').filter { it in upcoming }
                order = Order.entries.firstOrNull { it.name == prefs.getString(user, null) } ?: Order.SHORTEST
                val speed = prefs.getInt("speed", prefs.getInt("$user.speed", 10))
                if (!prefs.contains("speed")) prefs.edit().putInt("speed", speed).apply()
                options = PlaybackOptions(speed, prefs.getInt("$user.back", 15),
                    prefs.getInt("$user.forward", 30), prefs.getBoolean("$user.skip", false))
                window = AudioWindow(prefs.getInt("$user.aheadHours", 3), prefs.getInt("$user.historyHours", 3))
                mode = NetworkMode.entries.firstOrNull { it.name == prefs.getString("$user.network", null) } ?: NetworkMode.WIFI
                current?.takeIf { it.audioUri != null }?.let { load(it, false) }
                replan()
                cleanHistory()
            }
            changed?.invoke()
        }
    }

    fun reloadCatalog() {
        if (BuildConfig.DEBUG) return
        val channel = applicationContext.session.getString("channel", null).orEmpty()
        if (channel != user || user.isEmpty()) {
            refreshJob?.cancel()
            if (user.isNotEmpty()) {
                savePosition()
                engine.stop()
                engine.clearMediaItems()
                rows = emptyList()
                user = ""
                downloads.cancelSelection()
                replan()
                changed?.invoke()
            }
            if (channel.isNotEmpty()) initializeCatalog()
            return
        }
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val fresh = retryDatabaseContention { db.readReserve(this@PlaybackService, user) }
            ensureActive()
            val modified = fresh != rows
            rows = fresh
            replan()
            if (modified) changed?.invoke()
        }
    }

    fun sort(value: Order) {
        order = value
        prefs.edit().putString(user, order.name).apply()
        replan()
        changed?.invoke()
    }

    fun setWindow(value: AudioWindow) {
        window = value
        prefs.edit().putInt("$user.aheadHours", value.aheadHours)
            .putInt("$user.historyHours", value.historyHours).apply()
        cleanHistory()
        replan()
        changed?.invoke()
    }

    private fun cleanHistory() {
        val snapshot = rows.ordered(order)
        val policy = window
        if (policy.expiredHistory(snapshot).isEmpty()) return
        val directory = java.io.File(filesDir, "audio/" + android.net.Uri.encode(user))
        scope.launch {
            val cleaned = withContext(Dispatchers.IO) { policy.prune(snapshot, directory) }
            val removed = snapshot.zip(cleaned).filter { (before, after) -> before.audioUri != after.audioUri }
                .map { it.first.videoId }.toSet()
            if (removed.isNotEmpty()) {
                rows = rows.map { if (it.videoId in removed) it.copy(audioUri = null) else it }
                db.queue().update(rows.filter { it.videoId in removed })
                changed?.invoke()
            }
        }
    }

    fun setSpeed(tenths: Int) {
        if (tenths == options.speedTenths) return
        options = options.copy(speedTenths = tenths)
        prefs.edit().putInt("speed", tenths).apply()
        engine.setPlaybackSpeed(tenths / 10f)
    }

    fun configure(value: PlaybackOptions) {
        options = value.copy(speedTenths = options.speedTenths)
        prefs.edit().putInt("$user.back", value.backSeconds)
            .putInt("$user.forward", value.aheadSeconds).putBoolean("$user.skip", value.skipEpisodes).apply()
        changed?.invoke()
    }

    fun seek(ms: Long) {
        pausedAt = null
        engine.seekTo(ms)
        savePosition()
    }

    fun jump(forward: Boolean) {
        current?.let { seek(options.seek(position, it.durationMs, forward)) }
    }

    fun play() {
        pausedAt?.let { engine.seekTo(resumeAt(position, SystemClock.elapsedRealtime() - it)) }
        pausedAt = null
        engine.play()
    }

    fun toggle() { if (playing) engine.pause() else play() }

    private fun external(forward: Boolean) {
        if (!options.skipEpisodes) return jump(forward)
        navigate(forward)
    }

    fun navigate(forward: Boolean) {
        val target = rows.adjacentPlayable(forward, order, returned) ?: return
        val leaving = current
        downloads.cancelSelection()
        savePosition()
        if (!forward && leaving != null) rememberReturned(listOf(leaving.videoId) + (returned - leaving.videoId))
        change(rows.switchEpisode(target, forward, System.currentTimeMillis()))
    }

    private inner class Controls(player: Player) : ForwardingPlayer(player) {
        override fun play() = this@PlaybackService.play()
        override fun seekToNext() = external(true)
        override fun seekToPrevious() = external(false)
        override fun seekToNextMediaItem() = external(true)
        override fun seekToPreviousMediaItem() = external(false)
        override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
            .addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM).build()
        override fun isCommandAvailable(command: Int) = availableCommands.contains(command)
    }

    override fun onDestroy() {
        applicationContext.session.unregisterOnSharedPreferenceChangeListener(channelListener)
        downloads.close()
        RefillCoordinator.detach(this)
        scope.cancel()
        removeSession(session)
        session.release()
        artwork.close()
        engine.release()
        db.close()
        super.onDestroy()
    }
}
