package top.polonair.walteryt

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class QueueActivity : ComponentActivity() {
    private val db by lazy { Room.databaseBuilder(applicationContext, Library::class.java, "library.db").build() }
    private lateinit var player: ExoPlayer
    private var rows = emptyList<Episode>()
    private val current get() = rows.singleOrNull { it.section == Section.CURRENT }
    private var order = Order.SHORTEST
    private val pad by lazy { (16 * resources.displayMetrics.density).toInt() }
    private val mint = Color.rgb(109, 239, 190)
    private lateinit var clock: TextView
    private lateinit var toggle: Button
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { render(false) }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        onBackPressedDispatcher.addCallback(this, back)
        player = ExoPlayer.Builder(this).build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) finishEpisode()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (::toggle.isInitialized) refresh()
            }
        })
        lifecycleScope.launch {
            val account: Account? = prepareCatalog(db)
            if (account != null) {
                rows = db.queue().read(account.id)
                val saved = getSharedPreferences("queue", MODE_PRIVATE).getString(account.id, null)
                order = Order.entries.firstOrNull { it.name == saved } ?: Order.SHORTEST
            }
            current?.let { load(it, false) }
            render(false)
            while (true) {
                delay(500)
                if (player.isPlaying) {
                    refresh()
                    savePosition()
                }
            }
        }
    }

    private fun load(item: Episode, start: Boolean) {
        player.setMediaItem(MediaItem.fromUri(requireNotNull(item.audioUri)), item.positionMs)
        player.prepare()
        player.playWhenReady = start
    }

    private fun savePosition() {
        val item = current ?: return
        val ms = player.currentPosition.coerceIn(0, item.durationMs)
        rows = rows.map { if (it == item) item.copy(positionMs = ms) else it }
        lifecycleScope.launch { db.queue().save(item.accountId, item.videoId, ms) }
    }

    private fun change(next: List<Episode>) {
        rows = next
        lifecycleScope.launch {
            db.withTransaction { db.queue().update(next) }
        }
        current?.let { load(it, true) } ?: player.clearMediaItems()
        render(back.isEnabled && current != null)
    }

    private fun moveToHistory(item: Episode) {
        AlertDialog.Builder(this)
            .setTitle(item.title)
            .setMessage("Переместить выпуск в историю? Позиция сохранится.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("В историю") { _, _ ->
                val found = rows.singleOrNull { it.videoId == item.videoId && it.section == Section.NEXT }
                if (found != null) {
                    val heard = found.toHistory(System.currentTimeMillis(), false)
                    rows = rows.map { if (it == found) heard else it }
                    lifecycleScope.launch { db.queue().update(listOf(heard)) }
                    render(false)
                }
            }.show()
    }

    private fun finishEpisode() {
        val old = current ?: return
        val history = rows.map { if (it == old) it.toHistory(System.currentTimeMillis(), true) else it }
        val next = history.ordered(order).firstOrNull { it.section == Section.NEXT && it.audioUri != null }
        change(if (next == null) history else history.select(next.videoId))
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun LinearLayout.label(value: String, size: Float, color: Int = Color.WHITE) =
        TextView(context).also {
            it.setTextColor(color)
            it.textSize = size
            it.text = value
            it.setPadding(0, pad / 2, 0, pad / 2)
            addView(it)
        }

    private fun LinearLayout.button(title: String, click: () -> Unit) =
        Button(context).also {
            it.text = title
            it.isAllCaps = false
            it.setTextColor(mint)
            it.setOnClickListener { click() }
            addView(it)
        }

    private fun render(detail: Boolean) {
        back.isEnabled = detail
        val root = column().apply {
            setBackgroundColor(Color.rgb(16, 25, 32))
            setPadding(pad, pad * 2, pad, pad * 2)
        }
        val list = column()
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val active = current
        if (detail && active != null) {
            list.button("К очереди") { render(false) }
            list.label(active.title, 30f).setTypeface(null, Typeface.BOLD)
            list.label(active.channel, 18f, mint)
            list.button("Назад на 15 с") { player.seekTo((player.currentPosition - 15000).coerceAtLeast(0)) }
            list.button("Вперёд на 30 с") { player.seekTo((player.currentPosition + 30000).coerceAtMost(active.durationMs)) }
        } else {
            list.label("Очередь", 28f).setTypeface(null, Typeface.BOLD)
            if (rows.isEmpty()) list.label("Пока нет выпусков", 16f)
            val sorted = rows.ordered(order)
            for ((section, title) in listOf(Section.HISTORY to "Прослушано", Section.CURRENT to "Сейчас", Section.NEXT to "Далее")) {
                val group = sorted.filter { it.section == section }
                if (group.isEmpty()) continue
                list.label(title, 14f, mint)
                if (section == Section.NEXT) {
                    val names = listOf("Сначала старые", "Сначала новые", "Сначала короткие", "Сначала длинные")
                    list.button(names[order.ordinal]) {
                        order = Order.entries[(order.ordinal + 1) % Order.entries.size]
                        getSharedPreferences("queue", MODE_PRIVATE).edit()
                            .putString(group.first().accountId, order.name).apply()
                        render(false)
                    }
                }
                group.forEach { item ->
                    list.label(item.title, 19f).apply {
                        setPadding(0, pad, 0, pad)
                        if (section == Section.NEXT) {
                            setOnLongClickListener { moveToHistory(item); true }
                        }
                        setOnClickListener {
                            if (section == Section.CURRENT) render(true)
                            else if (item.audioUri != null) {
                                savePosition()
                                change(rows.select(item.videoId))
                            }
                        }
                    }
                }
            }
        }
        if (active != null) {
            if (!detail) root.label(active.title, 18f, mint).apply {
                gravity = Gravity.CENTER
                setOnClickListener { render(true) }
            }
            clock = root.label("", 16f).apply { gravity = Gravity.CENTER }
            toggle = root.button("") {
                if (player.playWhenReady) {
                    player.pause()
                    savePosition()
                } else player.play()
                refresh()
            }
            refresh()
        }
        setContentView(root)
    }

    private fun refresh() {
        val item = current ?: return
        fun time(ms: Long) = "%d:%02d".format(java.util.Locale.ROOT, ms / 60000, ms / 1000 % 60)
        val stamp = "${time(player.currentPosition)} / ${time(item.durationMs)}"
        if (clock.text != stamp) clock.text = stamp
        val title = if (player.playWhenReady) "Пауза" else "Слушать"
        if (toggle.text != title) toggle.text = title
    }

    override fun onStop() {
        player.pause()
        savePosition()
        super.onStop()
    }

    override fun onDestroy() {
        player.release()
        db.close()
        super.onDestroy()
    }
}
