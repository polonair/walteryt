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
import android.content.*
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class QueueActivity : ComponentActivity() {
    private lateinit var playback: PlaybackService
    private val current get() = playback.current
    private var scrub: SeekBar? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            playback = (binder as PlaybackService.Local).service
            playback.changed = { render(back.isEnabled && current != null) }
            render(false)
        }
        override fun onServiceDisconnected(name: ComponentName) { finish() }
    }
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
        bindService(Intent(this, PlaybackService::class.java).setAction("local"), connection, BIND_AUTO_CREATE)
        lifecycleScope.launch {
            while (true) {
                delay(500)
                if (::toggle.isInitialized) refresh()
            }
        }
    }

    private fun choose(title: String, range: IntRange, value: Int, apply: (Int) -> Unit) {
        val picker = NumberPicker(this).apply {
            minValue = range.first
            maxValue = range.last
            this.value = value
            wrapSelectorWheel = false
        }
        AlertDialog.Builder(this).setTitle(title).setView(picker)
            .setPositiveButton("Готово") { _, _ -> picker.clearFocus(); apply(picker.value) }
            .setNegativeButton("Отмена", null).show()
    }

    private fun sleep() {
        fun set(minutes: Int?) {
            playback.timer.set(minutes, SystemClock.elapsedRealtime())
            render(true)
        }
        AlertDialog.Builder(this).setTitle("Таймер сна")
            .setItems(arrayOf("Выключить", "До конца выпуска", "Задать минуты")) { _, index ->
                when (index) {
                    0 -> set(null)
                    1 -> set(0)
                    else -> choose("Минуты", 5..120, 30) { set(it) }
                }
            }.show()
    }

    private fun moveToHistory(item: Episode) {
        AlertDialog.Builder(this)
            .setTitle(item.title)
            .setMessage("Переместить выпуск в историю? Позиция сохранится.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("В историю") { _, _ ->
                playback.archive(item.videoId)
            }.show()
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
        val rows = playback.rows
        val order = playback.order
        scrub = null
        if (detail && active != null) {
            list.button("К очереди") { render(false) }
            list.label(active.title, 30f).setTypeface(null, Typeface.BOLD)
            list.label(active.channel, 18f, mint)
            val options = playback.options
            scrub = SeekBar(this).apply {
                max = active.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                contentDescription = "Позиция воспроизведения"
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(view: SeekBar, value: Int, fromUser: Boolean) {}
                    override fun onStartTrackingTouch(view: SeekBar) {}
                    override fun onDestroy() {
        if (::playback.isInitialized) playback.changed = null
        unbindService(connection)
        super.onDestroy()
    }
}
