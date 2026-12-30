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
    private var queueScroll: ScrollView? = null
    private var audioStatus: TextView? = null
    private var syncStatus: TextView? = null
    private val catalogListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!BuildConfig.DEBUG && !isFinishing) when (key) {
            "status" -> syncStatus?.text = session.getString("status", "Войдите в YouTube на главном экране")
            "channel" -> recreate()
            "revision" -> if (::playback.isInitialized) playback.reloadCatalog()
        }
    }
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
        session.registerOnSharedPreferenceChangeListener(catalogListener)
        onBackPressedDispatcher.addCallback(this, back)
        bindService(Intent(this, PlaybackService::class.java).setAction("local"), connection, BIND_AUTO_CREATE)
        lifecycleScope.launch {
            while (true) {
                delay(500)
                audioStatus?.let { label ->
                    val status = playback.downloads.status
                    if (label.text != status) label.text = status
                    label.visibility = if (status.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
                }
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

    private fun requestAudio(item: Episode) {
        if (!canResolve(item)) return openVideo(item)
        fun download(consent: Boolean) {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 201)
            }
            playback.downloads.request(item, consent)
        }
        when (playback.downloads.permission(false)) {
            Permission.WAIT -> Toast.makeText(this, "Нет подключения к сети", Toast.LENGTH_SHORT).show()
            Permission.ALLOWED -> download(false)
            Permission.ASK -> AlertDialog.Builder(this).setTitle("Мобильная сеть")
                .setMessage("Скачать только «${item.title}» через мобильную сеть?")
                .setPositiveButton("Скачать") { _, _ -> download(true) }
                .setNegativeButton("Отмена", null).show()
        }
    }

    private fun openVideo(item: Episode) {
        val link = youtubeLink(item.videoId, item.positionMs) ?: return
        try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link))) }
        catch (_: ActivityNotFoundException) { Toast.makeText(this, "Не удалось открыть YouTube", Toast.LENGTH_SHORT).show() }
    }

    private fun moveToHistory(item: Episode) {
        AlertDialog.Builder(this)
            .setTitle(item.title)
            .setMessage("Переместить выпуск в историю? Позиция сохранится.")
            .apply {
                if (!BuildConfig.DEBUG) setNeutralButton("Открыть в YouTube") { _, _ -> openVideo(item) }
            }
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
        val scroll = ScrollView(this).apply { addView(list) }
        val offset = if (!detail && !BuildConfig.DEBUG) queueScroll?.scrollY ?: 0 else 0
        queueScroll = if (detail) null else scroll
        if (offset > 0) scroll.post { scroll.scrollTo(0, offset) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (!BuildConfig.DEBUG) audioStatus = root.label(playback.downloads.status, 14f, mint).apply { maxLines = 4 }
        val active = current
        val rows = playback.rows
        val order = playback.order
        scrub = null
        if (detail && active != null) {
            list.button("К очереди") { render(false) }
            list.label(active.title, 30f).setTypeface(null, Typeface.BOLD)
            list.label(active.channel, 18f, mint)
            if (youtubeLink(active.videoId, 0) != null) {
                list.button("Открыть в YouTube") {
                    val link = youtubeLink(active.videoId, playback.position)
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link)))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(this, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            val options = playback.options
            scrub = SeekBar(this).apply {
                max = active.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                contentDescription = "Позиция воспроизведения"
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(view: SeekBar, value: Int, fromUser: Boolean) {}
                    override fun onStartTrackingTouch(view: SeekBar) {}
                    override fun onStopTrackingTouch(view: SeekBar) = playback.seek(view.progress.toLong())
                })
                list.addView(this)
            }
            list.button("Назад на ${options.backSeconds} с") { playback.jump(false) }
                .setOnLongClickListener {
                    choose("Назад, секунд", 5..60, options.backSeconds) {
                        playback.configure(playback.options.copy(backSeconds = it))
                    }
                    true
                }
            list.button("Вперёд на ${options.aheadSeconds} с") { playback.jump(true) }
                .setOnLongClickListener {
                    choose("Вперёд, секунд", 5..60, options.aheadSeconds) {
                        playback.configure(playback.options.copy(aheadSeconds = it))
                    }
                    true
                }
            val timer = playback.timer
            val sleepLabel = if (timer.endOfEpisode) "до конца выпуска" else timer.deadline?.let {
                "${(it - SystemClock.elapsedRealtime() + 59999) / 60000} мин"
            } ?: "выкл."
            list.button("Таймер · $sleepLabel") { sleep() }
            list.button(if (options.skipEpisodes) "Гарнитура · выпуски" else "Гарнитура · перемотка") {
                playback.configure(playback.options.copy(skipEpisodes = !options.skipEpisodes))
            }
        } else {
            list.label("Очередь", 28f).setTypeface(null, Typeface.BOLD)
            list.button("Хранение аудио") {
                val window = playback.window
                AlertDialog.Builder(this).setTitle("Хранение аудио")
                    .setItems(arrayOf("Загрузка · ${window.aheadHours} ч", "История · ${window.historyHours} ч", "Сеть")) { _, i ->
                        if (i == 0) choose("Загрузка, часы", 1..24, window.aheadHours) {
                            playback.setWindow(window.copy(aheadHours = it))
                        } else if (i == 1) choose("История, часы", 1..24, window.historyHours) {
                            playback.setWindow(window.copy(historyHours = it))
                        } else {
                            AlertDialog.Builder(this).setTitle("Загрузка аудио")
                                .setSingleChoiceItems(arrayOf("Только Wi-Fi", "Wi-Fi и мобильная сеть", "Только вручную"),
                                    playback.mode.ordinal) { dialog, index ->
                                    dialog.dismiss()
                                    playback.network(NetworkMode.entries[index])
                                }.show()
                        }
                    }.show()
            }
            if (!BuildConfig.DEBUG) {
                syncStatus = list.label(session.getString("status", null) ?: "Войдите в YouTube на главном экране", 15f, mint)
            } else if (rows.isEmpty()) list.label("Пока нет выпусков", 16f)
            val sorted = rows.ordered(order)
            for ((section, title) in listOf(Section.HISTORY to "Прослушано", Section.CURRENT to "Сейчас", Section.NEXT to "Далее")) {
                val group = sorted.filter { it.section == section }
                if (group.isEmpty()) continue
                list.label(title, 14f, mint)
                if (section == Section.NEXT) {
                    val names = listOf("Сначала старые", "Сначала новые", "Сначала короткие", "Сначала длинные")
                    list.button(names[order.ordinal]) {
                        playback.sort(Order.entries[(order.ordinal + 1) % Order.entries.size])
                    }
                }
                group.forEach { item ->
                    list.label(if (BuildConfig.DEBUG) item.title else (if (item.audioUri != null) "✓ " else "") + item.title + "\n" + item.channel + " · " + (if (item.availability == Availability.WAITING) "Эфир" else "%d:%02d".format(item.durationMs / 60000, item.durationMs / 1000 % 60)), 19f).apply {
                        setPadding(0, pad, 0, pad)
                        if (section == Section.NEXT) {
                            setOnLongClickListener { moveToHistory(item); true }
                        }
                        setOnClickListener {
                            if (section == Section.CURRENT) render(true)
                            else if (item.audioUri != null) playback.select(item.videoId)
                            else requestAudio(item)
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
            val controls = LinearLayout(this)
            root.addView(controls)
            toggle = controls.button("") {
                if (active.audioUri == null && !playback.hasMedia) requestAudio(active) else playback.toggle()
                refresh()
            }
            toggle.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            rate = controls.button("") { speedDialog() }
            refresh()
        }
        setContentView(root)
    }

    private lateinit var rate: Button

    private fun speedLabel(tenths: Int) = "${tenths / 10f}×"

    private fun speedDialog() {
        val panel = column().apply { setPadding(pad, pad, pad, 0) }
        val stepper = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val slider = SeekBar(this).apply { max = 25 }
        panel.addView(stepper)
        val minus = stepper.button("−0.1") {}
        val value = stepper.label("", 26f, mint).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val plus = stepper.button("+0.1") {}
        panel.addView(slider, LinearLayout.LayoutParams(-1, pad * 3))
        val presets = LinearLayout(this)
        panel.addView(presets)
        fun select(tenths: Int) {
            playback.setSpeed(tenths)
            value.text = speedLabel(tenths)
            slider.progress = tenths - 5
            slider.contentDescription = "Скорость ${value.text}"
            minus.isEnabled = tenths > 5
            plus.isEnabled = tenths < 30
            refresh()
        }
        minus.setOnClickListener { select(playback.options.speedTenths - 1) }
        plus.setOnClickListener { select(playback.options.speedTenths + 1) }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(view: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) select(progress + 5)
            }
            override fun onStartTrackingTouch(view: SeekBar) {}
            override fun onStopTrackingTouch(view: SeekBar) {}
        })
        for (speed in listOf(10, 12, 15, 20)) {
            presets.button(speedLabel(speed)) { select(speed) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setPadding(0, 0, 0, 0)
            }
        }
        select(playback.options.speedTenths)
        AlertDialog.Builder(this).setTitle("Скорость воспроизведения")
            .setView(panel).setPositiveButton("Готово", null).show()
    }

    private fun refresh() {
        val item = current ?: return
        fun time(ms: Long) = "%d:%02d".format(java.util.Locale.ROOT, ms / 60000, ms / 1000 % 60)
        scrub?.let { if (!it.isPressed) it.progress = playback.position.toInt() }
        val stamp = "${time(playback.position)} / ${time(item.durationMs)}"
        if (clock.text != stamp) clock.text = stamp
        val speed = speedLabel(playback.options.speedTenths)
        if (rate.text != speed) {
            rate.text = speed
            rate.contentDescription = "Скорость воспроизведения · $speed"
        }
        val title = if (playback.playing) "Пауза" else "Слушать"
        if (toggle.text != title) toggle.text = title
    }

    override fun onDestroy() {
        if (::playback.isInitialized) playback.changed = null
        session.unregisterOnSharedPreferenceChangeListener(catalogListener)
        unbindService(connection)
        super.onDestroy()
    }
}
