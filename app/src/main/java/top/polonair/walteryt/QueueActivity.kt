package top.polonair.walteryt

import android.app.AlertDialog
import android.content.*
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class QueueActivity : ComponentActivity() {
    private lateinit var playback: PlaybackService
    private var queueScroll: ScrollView? = null
    // Zero is an explicit position, including when the user scrolled up to history.
    private var queueScrollY: Int? = null
    private var audioStatus: TextView? = null
    private var offlineStatus: TextView? = null
    private val catalogListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!BuildConfig.DEBUG && !isFinishing) when (key) {
            "channel" -> {
                queueScrollY = null
                render(false)
            }
            "revision" -> if (::playback.isInitialized) playback.reloadCatalog()
        }
    }
    private val current get() = playback.current
    private var scrub: SeekBar? = null
    private var clock: TextView? = null
    private var toggle: TextView? = null
    private var rate: TextView? = null
    private var miniProgress: ProgressBar? = null
    private var miniClock: TextView? = null
    private var miniToggle: TextView? = null
    private var currentProgress: ProgressBar? = null
    private var currentPercent: TextView? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            playback = (binder as PlaybackService.Local).service
            playback.changed = { render(back.isEnabled && current != null) }
            render(false)
        }
        override fun onServiceDisconnected(name: ComponentName) { finish() }
    }
    private val pad by lazy { WalterUi.dp(this, 16) }
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { render(false) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        queueScrollY?.let { outState.putInt("queueScrollY", it) }
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        queueScrollY = state?.getInt("queueScrollY", -1)?.takeIf { it >= 0 }
        window.statusBarColor = WalterUi.background
        window.navigationBarColor = WalterUi.background
        session.registerOnSharedPreferenceChangeListener(catalogListener)
        onBackPressedDispatcher.addCallback(this, back)
        bindService(Intent(this, PlaybackService::class.java).setAction("local"), connection, BIND_AUTO_CREATE)
        lifecycleScope.launch {
            while (true) {
                delay(500)
                if (::playback.isInitialized) {
                    audioStatus?.let { label ->
                        val status = playback.downloads.status
                        if (label.text != status) label.text = status
                        label.visibility = if (status.isEmpty()) View.GONE else View.VISIBLE
                    }
                    refresh()
                }
            }
        }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun label(value: String, size: Float, color: Int = WalterUi.text) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    private fun icon(value: String, description: String, click: () -> Unit) = TextView(this).apply {
        text = value
        contentDescription = description
        setTextColor(WalterUi.text)
        textSize = 23f
        gravity = Gravity.CENTER
        minWidth = WalterUi.dp(this@QueueActivity, 48)
        minHeight = WalterUi.dp(this@QueueActivity, 48)
        isClickable = true
        isFocusable = true
        setOnClickListener { click() }
    }

    private fun title(value: String, size: Float) = label(value, size).apply {
        setTypeface(typeface, Typeface.BOLD)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun formatDuration(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000)
        val hours = total / 3600
        return if (hours > 0) "%d:%02d:%02d".format(Locale.ROOT, hours, total / 60 % 60, total % 60)
        else "%d:%02d".format(Locale.ROOT, total / 60, total % 60)
    }

    private fun published(date: Long) = SimpleDateFormat("d MMM", Locale.forLanguageTag("ru"))
        .format(Date(date)).replaceFirstChar { it.lowercase(Locale.forLanguageTag("ru")) }

    private fun roundedPanel(color: Int = WalterUi.surface, radius: Int = 18) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = WalterUi.rounded(this@QueueActivity, color, radius)
        clipToOutline = true
    }

    private fun toolbar(queue: Boolean): LinearLayout = row().apply {
        val height = WalterUi.dp(this@QueueActivity, 52)
        val compact = resources.displayMetrics.widthPixels / resources.displayMetrics.density < 240f
        if (queue) {
            val brand = row().apply {
                val size = WalterUi.dp(this@QueueActivity, if (compact) 26 else 34)
                addView(ImageView(this@QueueActivity).apply {
                    setImageResource(R.drawable.walter_equalizer)
                }, LinearLayout.LayoutParams(size, size).apply {
                    marginEnd = WalterUi.dp(this@QueueActivity, 8)
                })
                addView(label("WalterYT", if (compact) 15f else 20f).apply {
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
            addView(brand, LinearLayout.LayoutParams(0, height, 1f))
            addView(icon("⚙", "Настройки") {
                startActivity(Intent(this@QueueActivity, MainActivity::class.java).putExtra("show_settings", true))
            })
        } else {
            addView(icon("⌄", "Свернуть плеер") { render(false) })
            addView(label("WalterYT", 19f).apply {
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, height, 1f))
            addView(icon("☷", "Очередь") { render(false) })
        }
    }

    private fun render(detail: Boolean) {
        if (!::playback.isInitialized) return
        back.isEnabled = detail && current != null
        queueScroll = null
        scrub = null
        clock = null
        toggle = null
        rate = null
        miniProgress = null
        miniClock = null
        miniToggle = null
        currentProgress = null
        currentPercent = null
        offlineStatus = null
        audioStatus = null
        val root = column().apply {
            setBackgroundColor(WalterUi.background)
            setPadding(pad, WalterUi.dp(this@QueueActivity, 4), pad, WalterUi.dp(this@QueueActivity, 4))
        }
        root.addView(toolbar(!detail))
        if (detail && current != null) buildPlayer(root) else buildQueue(root)
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                pad + bars.left,
                WalterUi.dp(this, 4) + bars.top,
                pad + bars.right,
                WalterUi.dp(this, 4) + bars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun buildQueue(root: LinearLayout) {
        val rows = playback.rows
        val top = column()
        top.addView(title("Очередь", 28f).apply { setPadding(0, pad / 2, 0, pad / 2) })
        val readyMs = cachedAheadMs(rows)
        val offline = label("●  Офлайн · ${offlineTimeLabel(readyMs)}", 14f, WalterUi.mint).apply {
            contentDescription = "Доступно офлайн ${offlineTimeLabel(readyMs)}"
            setPadding(0, 0, 0, pad / 2)
        }
        offlineStatus = offline
        top.addView(offline)
        val storedStatus = session.getString("status", null)
        if (!BuildConfig.DEBUG && !storedStatus.isNullOrBlank() &&
            (session.getBoolean("expired", false) || !session.contains("session") || storedStatus.contains("ошиб", true))) {
            top.addView(label(storedStatus, 13f, WalterUi.muted).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        }
        root.addView(top)

        val list = column()
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(list)
        }
        queueScroll = scroll
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val sorted = rows.ordered(playback.order)
        var currentHeading: View? = null
        val sections = listOf(Section.HISTORY to "Прослушано", Section.CURRENT to "Сейчас", Section.NEXT to "Далее")
        if (sorted.isEmpty()) {
            list.addView(label("Пока нет выпусков", 16f, WalterUi.muted).apply { setPadding(0, pad * 2, 0, pad) })
        }
        sections.forEach { (section, heading) ->
            val group = sorted.filter { it.section == section }
            if (group.isEmpty()) return@forEach
            val headingRow = row().apply {
                addView(title(heading, 17f), LinearLayout.LayoutParams(0, -2, 1f))
                if (section == Section.NEXT) addView(sortButton())
            }
            headingRow.setPadding(0, pad, 0, WalterUi.dp(this, 4))
            list.addView(headingRow)
            if (section == Section.CURRENT) currentHeading = headingRow
            group.forEach { list.addView(episodeRow(it, section)) }
        }
        if (!BuildConfig.DEBUG) {
            audioStatus = label(playback.downloads.status, 13f, WalterUi.mint).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            list.addView(audioStatus)
        }
        // The service may first render an empty queue while Room is loading.
        if (sorted.isNotEmpty()) scroll.doOnPreDraw {
            if (queueScroll !== scroll) return@doOnPreDraw
            scroll.scrollTo(0, queueScrollY ?: currentHeading?.top ?: 0)
            queueScrollY = scroll.scrollY
            scroll.setOnScrollChangeListener { _, _, y, _, _ ->
                if (queueScroll === scroll) queueScrollY = y
            }
        }
        current?.let { root.addView(miniPlayer(it)) }
    }

    private fun sortButton(): TextView = label("☷  ${sortName(playback.order)}  ▾", 13f, WalterUi.muted).apply {
        contentDescription = "Сортировка: ${sortName(playback.order)}"
        gravity = Gravity.CENTER_VERTICAL
        minHeight = WalterUi.dp(this@QueueActivity, 44)
        setPadding(pad / 2, 0, 0, 0)
        setOnClickListener {
            val popup = PopupMenu(this@QueueActivity, this)
            val values = listOf(Order.SHORTEST, Order.LONGEST, Order.NEWEST, Order.OLDEST)
            values.forEachIndexed { index, order ->
                popup.menu.add(0, index, index, sortName(order)).apply {
                    isCheckable = true
                    isChecked = playback.order == order
                }
            }
            popup.menu.setGroupCheckable(0, true, true)
            popup.setOnMenuItemClickListener { item ->
                playback.sort(values[item.itemId])
                render(false)
                true
            }
            popup.show()
        }
    }

    private fun sortName(order: Order) = when (order) {
        Order.SHORTEST -> "Сначала короткие"
        Order.LONGEST -> "Сначала длинные"
        Order.NEWEST -> "Сначала новые"
        Order.OLDEST -> "Сначала старые"
    }

    private fun episodeRow(item: Episode, section: Section): View {
        val isCurrent = section == Section.CURRENT
        val panel = row().apply {
            background = WalterUi.rounded(this@QueueActivity, if (isCurrent) WalterUi.selected else WalterUi.background, 15)
            minimumHeight = WalterUi.dp(this@QueueActivity, 76)
            setPadding(WalterUi.dp(this@QueueActivity, 8), WalterUi.dp(this@QueueActivity, 5), 0, WalterUi.dp(this@QueueActivity, 5))
            isClickable = true
            isFocusable = true
        }
        if (isCurrent) panel.addView(label("▮", 16f, WalterUi.mint).apply { gravity = Gravity.CENTER; contentDescription = "Сейчас воспроизводится" },
            LinearLayout.LayoutParams(WalterUi.dp(this, 24), -1))
        val art = episodeArtwork(item, 88, 56)
        panel.addView(art)
        val info = column().apply { setPadding(WalterUi.dp(this@QueueActivity, 10), 0, 0, 0) }
        info.addView(title(item.title, 15.5f))
        val duration = if (item.availability == Availability.WAITING) "Эфир" else formatDuration(item.durationMs)
        info.addView(label("${item.channel} · ${published(item.publishedMs)} · $duration", 12.5f, WalterUi.muted).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, WalterUi.dp(this@QueueActivity, 3), 0, 0)
        })
        if (isCurrent && item.durationMs > 0) {
            val percent = (playback.position.toDouble() / item.durationMs).coerceIn(0.0, 1.0)
            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = (percent * max).toInt()
                progressTintList = android.content.res.ColorStateList.valueOf(WalterUi.mint)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(WalterUi.track)
                contentDescription = "Прослушано ${(percent * 100).toInt()}%"
            }
            currentProgress = progress
            val progressLine = row().apply {
                addView(progress, LinearLayout.LayoutParams(0, WalterUi.dp(this@QueueActivity, 4), 1f))
                val percentLabel = label("${(percent * 100).toInt()} %", 10f, WalterUi.muted).apply {
                    setPadding(WalterUi.dp(this@QueueActivity, 7), 0, 0, 0)
                }
                currentPercent = percentLabel
                addView(percentLabel)
            }
            info.addView(progressLine, LinearLayout.LayoutParams(-1, WalterUi.dp(this, 12)).apply { topMargin = WalterUi.dp(this@QueueActivity, 6) })
        }
        panel.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        val state = when {
            item.audioUri != null -> "✓"
            item.availability == Availability.WAITING -> "◷"
            section == Section.HISTORY -> "✓"
            else -> "↓"
        }
        panel.addView(icon(state, when {
            item.audioUri != null -> "Скачано"
            item.availability == Availability.WAITING -> "Ожидается эфир"
            section == Section.HISTORY -> "Прослушано"
            else -> "Скачать"
        }) { if (!isCurrent && item.audioUri == null) requestAudio(item) }.apply {
            setTextColor(if (item.audioUri != null || section == Section.HISTORY) WalterUi.mint else WalterUi.muted)
            textSize = 18f
        })
        panel.addView(icon("⋮", "Действия: ${item.title}") { episodeMenu(item, section, panel) })
        panel.setOnClickListener {
            when {
                section == Section.CURRENT -> render(true)
                item.audioUri != null -> playback.select(item.videoId)
                else -> requestAudio(item)
            }
        }
        return panel
    }

    private fun episodeMenu(item: Episode, section: Section, anchor: View) {
        val popup = PopupMenu(this, anchor)
        if (section == Section.NEXT) popup.menu.add("Переместить в историю")
        if (!BuildConfig.DEBUG) popup.menu.add("Открыть в YouTube")
        popup.setOnMenuItemClickListener { menu ->
            if (menu.title == "Переместить в историю") moveToHistory(item)
            else if (menu.title == "Открыть в YouTube") openVideo(item)
            true
        }
        popup.show()
    }

    private fun miniPlayer(item: Episode): View {
        val panel = roundedPanel(WalterUi.miniSurface, 18).apply {
            elevation = WalterUi.dp(this@QueueActivity, 8).toFloat()
            setPadding(WalterUi.dp(this@QueueActivity, 10), WalterUi.dp(this@QueueActivity, 8), WalterUi.dp(this@QueueActivity, 8), WalterUi.dp(this@QueueActivity, 8))
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            this.progress = if (item.durationMs > 0) ((playback.position.toDouble() / item.durationMs).coerceIn(0.0, 1.0) * max).toInt() else 0
            progressTintList = android.content.res.ColorStateList.valueOf(WalterUi.mint)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(WalterUi.track)
        }
        panel.addView(progress, LinearLayout.LayoutParams(-1, WalterUi.dp(this, 3)))
        miniProgress = progress
        val compact = resources.displayMetrics.widthPixels / resources.displayMetrics.density < 240f
        val content = row().apply { setPadding(0, WalterUi.dp(this@QueueActivity, 6), 0, 0) }
        content.addView(episodeArtwork(item, if (compact) 36 else 48, if (compact) 36 else 48))
        val details = column().apply { setPadding(WalterUi.dp(this@QueueActivity, 8), 0, 0, 0) }
        details.addView(title(item.title, if (compact) 12f else 14f).apply { if (compact) maxLines = 1 })
        val duration = label("", 11f, WalterUi.muted).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        miniClock = duration
        details.addView(duration)
        content.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        val speed = icon(speedLabel(playback.options.speedTenths), "Скорость ${speedLabel(playback.options.speedTenths)}") { speedDialog() }.apply {
            textSize = 13f
            setTextColor(WalterUi.mint)
        }
        rate = speed
        val play = icon(if (playback.playing) "Ⅱ" else "▶", if (playback.playing) "Пауза" else "Продолжить") { playback.toggle(); refresh() }.apply {
            textSize = 23f
            setTextColor(WalterUi.mint)
        }
        miniToggle = play
        if (compact) {
            panel.addView(content)
            panel.addView(row().apply {
                gravity = Gravity.END
                addView(speed)
                addView(play)
            })
        } else {
            content.addView(speed)
            content.addView(play)
            panel.addView(content)
        }
        panel.setOnClickListener { render(true) }
        details.setOnClickListener { render(true) }
        return panel
    }

    private fun buildPlayer(root: LinearLayout) {
        val active = current ?: return
        val content = column().apply { setPadding(0, 0, 0, WalterUi.dp(this@QueueActivity, 4)) }
        val scroll = ScrollView(this).apply { isFillViewport = false; addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val widthDp = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt() - 2 * 16
        val compact = widthDp < 240
        val coverScale = if (compact) .55f else .90f
        val heightDp = (widthDp * coverScale).toInt().coerceIn(if (compact) 100 else 140, 340)
        val cover = episodeArtwork(active, widthDp, heightDp)
        content.addView(cover)
        val heading = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, pad, 0, 0) }
        heading.addView(title(active.title, if (compact) 18f else 25f), LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(icon("♡", "Нравится") {}.apply {
            isEnabled = false
            alpha = .55f
            textSize = 28f
        })
        content.addView(heading)
        content.addView(label(active.channel, 17f, WalterUi.muted).apply { setPadding(0, 2, 0, pad) })
        val seek = SeekBar(this).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(WalterUi.mint)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(WalterUi.track)
            thumbTintList = android.content.res.ColorStateList.valueOf(WalterUi.mint)
            contentDescription = "Позиция воспроизведения"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: SeekBar, value: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(view: SeekBar) {}
                override fun onStopTrackingTouch(view: SeekBar) {
                    playback.seek(active.durationMs * view.progress / view.max)
                }
            })
        }
        content.addView(seek)
        scrub = seek
        val times = row().apply {
            addView(label("", 13f, WalterUi.muted).also { clock = it }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(label(formatDuration(active.durationMs), 13f, WalterUi.muted))
        }
        content.addView(times)
        val controls = transport(active)
        root.addView(controls)
        bottomActions(active).also { root.addView(it) }
        refresh()
    }

    private fun transport(active: Episode): LinearLayout = row().apply {
        val compact = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt() - 2 * 16 < 240
        orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        val previous = icon("|◀", "Предыдущий выпуск") { playback.navigate(false); render(true) }
        val rewind = icon("↶\n${playback.options.backSeconds}", "Назад на ${playback.options.backSeconds} с") { playback.jump(false) }
        val play = icon(if (playback.playing) "Ⅱ" else "▶", if (playback.playing) "Пауза" else "Продолжить") { playback.toggle(); refresh() }.apply {
            textSize = 30f
            setTextColor(WalterUi.background)
            background = WalterUi.rounded(this@QueueActivity, WalterUi.mint, 50)
            minWidth = WalterUi.dp(this@QueueActivity, if (compact) 56 else 64)
            minHeight = WalterUi.dp(this@QueueActivity, if (compact) 56 else 64)
        }
        toggle = play
        val forward = icon("↷\n${playback.options.aheadSeconds}", "Вперёд на ${playback.options.aheadSeconds} с") { playback.jump(true) }
        val next = icon("▶|", "Следующий выпуск") { playback.navigate(true); render(true) }
        val available = playback.rows.filter { it.audioUri != null && it.availability != Availability.WAITING }
        previous.isEnabled = available.any { it.section == Section.HISTORY }
        next.isEnabled = available.any { it.section == Section.NEXT }
        previous.alpha = if (previous.isEnabled) 1f else .35f
        next.alpha = if (next.isEnabled) 1f else .35f
        if (compact) {
            addView(row().apply {
                gravity = Gravity.CENTER
                addView(previous, LinearLayout.LayoutParams(0, WalterUi.dp(this@QueueActivity, 48), 1f))
                addView(next, LinearLayout.LayoutParams(0, WalterUi.dp(this@QueueActivity, 48), 1f))
            })
            addView(row().apply {
                gravity = Gravity.CENTER
                listOf(rewind, play, forward).forEach { button ->
                    addView(button, LinearLayout.LayoutParams(0, WalterUi.dp(this@QueueActivity, 64), 1f))
                }
            })
        } else {
            listOf(previous, rewind, play, forward, next).forEachIndexed { i, button ->
                addView(button, LinearLayout.LayoutParams(0, WalterUi.dp(this@QueueActivity, if (i == 2) 72 else 64), 1f))
            }
        }
    }

    private fun bottomActions(active: Episode): LinearLayout = row().apply {
        gravity = Gravity.CENTER
        val actions = listOf<Triple<String, String, () -> Unit>>(
            Triple(speedLabel(playback.options.speedTenths), "Скорость воспроизведения") { speedDialog() },
            Triple("◷", "Таймер сна") { sleep() },
            Triple("▶", "Открыть в YouTube") { openVideo(active) },
            Triple("▤", "Описание выпуска") {},
            Triple("▱", "Комментарии") {}
        )
        actions.forEachIndexed { index, (symbol, description, click) ->
            val button = icon(symbol, description, click).apply {
                textSize = if (index == 0) 16f else 23f
                setTextColor(if (index == 0) WalterUi.mint else WalterUi.text)
                if (index >= 3) { isEnabled = false; alpha = .4f }
            }
            if (index == 0) rate = button
            addView(button, LinearLayout.LayoutParams(0, WalterUi.dp(this@QueueActivity, 56), 1f))
        }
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
        val link = youtubeLink(item.videoId, if (item.videoId == current?.videoId) playback.position else item.positionMs) ?: return
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
        catch (_: ActivityNotFoundException) { Toast.makeText(this, "Не удалось открыть YouTube", Toast.LENGTH_SHORT).show() }
    }

    private fun moveToHistory(item: Episode) {
        AlertDialog.Builder(this).setTitle(item.title)
            .setMessage("Переместить выпуск в историю? Позиция сохранится.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("В историю") { _, _ -> playback.archive(item.videoId) }
            .apply { if (!BuildConfig.DEBUG) setNeutralButton("Открыть в YouTube") { _, _ -> openVideo(item) } }
            .show()
    }

    private fun sleep() {
        AlertDialog.Builder(this).setTitle("Таймер сна")
            .setItems(arrayOf("Выключить", "До конца выпуска", "Задать минуты")) { _, index ->
                when (index) {
                    0 -> playback.timer.set(null, SystemClock.elapsedRealtime())
                    1 -> playback.timer.set(0, SystemClock.elapsedRealtime())
                    else -> chooseMinutes()
                }
                refresh()
            }.show()
    }

    private fun chooseMinutes() {
        val picker = NumberPicker(this).apply { minValue = 5; maxValue = 120; value = 30; wrapSelectorWheel = false }
        AlertDialog.Builder(this).setTitle("Минуты").setView(picker)
            .setPositiveButton("Готово") { _, _ -> picker.clearFocus(); playback.timer.set(picker.value, SystemClock.elapsedRealtime()); refresh() }
            .setNegativeButton("Отмена", null).show()
    }

    private fun speedLabel(tenths: Int): String = if (tenths % 10 == 0) "${tenths / 10}×"
        else String.format(Locale.forLanguageTag("ru"), "%.1f×", tenths / 10f)

    private fun speedDialog() {
        val panel = column().apply { setPadding(pad, pad, pad, 0) }
        val slider = SeekBar(this).apply { max = 25 }
        val stepper = row()
        panel.addView(stepper)
        val minus = icon("−0.1", "Медленнее") {}
        val value = label("", 24f, WalterUi.mint).apply { gravity = Gravity.CENTER }
        val plus = icon("+0.1", "Быстрее") {}
        stepper.addView(minus, LinearLayout.LayoutParams(0, -2, 1f))
        stepper.addView(value, LinearLayout.LayoutParams(0, -2, 1f))
        stepper.addView(plus, LinearLayout.LayoutParams(0, -2, 1f))
        panel.addView(slider)
        val presets = row()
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
            override fun onProgressChanged(view: SeekBar, progress: Int, fromUser: Boolean) { if (fromUser) select(progress + 5) }
            override fun onStartTrackingTouch(view: SeekBar) {}
            override fun onStopTrackingTouch(view: SeekBar) {}
        })
        listOf(10, 12, 15, 20).forEach { speed ->
            presets.addView(icon(speedLabel(speed), speedLabel(speed)) { select(speed) }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        select(playback.options.speedTenths)
        AlertDialog.Builder(this).setTitle("Скорость воспроизведения")
            .setView(panel).setPositiveButton("Готово", null).show()
    }

    private fun refresh() {
        if (!::playback.isInitialized) return
        val item = current ?: return
        val position = playback.position.coerceAtLeast(0)
        offlineStatus?.let {
            val value = "●  Офлайн · ${offlineTimeLabel(cachedAheadMs(playback.rows))}"
            val description = "Доступно офлайн ${value.substringAfter("· ")}"
            if (it.text.toString() != value) it.text = value
            if (it.contentDescription != description) it.contentDescription = description
        }
        scrub?.let { seek ->
            if (!seek.isPressed && item.durationMs > 0) {
                val value = ((position.toDouble() / item.durationMs).coerceIn(0.0, 1.0) * seek.max).toInt()
                if (seek.progress != value) seek.progress = value
            }
        }
        currentProgress?.let {
            if (item.durationMs > 0) {
                val value = ((position.toDouble() / item.durationMs).coerceIn(0.0, 1.0) * it.max).toInt()
                if (it.progress != value) it.progress = value
            }
        }
        currentPercent?.let {
            if (item.durationMs > 0) {
                val value = "${(position.toDouble() / item.durationMs).coerceIn(0.0, 1.0).times(100).toInt()} %"
                if (it.text.toString() != value) it.text = value
            }
        }
        clock?.let {
            val value = formatDuration(position)
            val description = "$value / ${formatDuration(item.durationMs)}"
            if (it.text.toString() != value) it.text = value
            if (it.contentDescription != description) it.contentDescription = description
        }
        toggle?.let {
            val value = if (playback.playing) "Ⅱ" else "▶"
            val description = if (playback.playing) "Пауза" else "Слушать"
            if (it.text.toString() != value) it.text = value
            if (it.contentDescription != description) it.contentDescription = description
        }
        miniClock?.let {
            val value = "${item.channel} · ${formatDuration(position)} / ${formatDuration(item.durationMs)}"
            val description = "${formatDuration(position)} / ${formatDuration(item.durationMs)}"
            if (it.text.toString() != value) it.text = value
            if (it.contentDescription != description) it.contentDescription = description
        }
        miniProgress?.let {
            if (item.durationMs > 0) {
                val value = ((position.toDouble() / item.durationMs).coerceIn(0.0, 1.0) * it.max).toInt()
                if (it.progress != value) it.progress = value
            }
        }
        miniToggle?.let {
            val value = if (playback.playing) "Ⅱ" else "▶"
            val description = if (playback.playing) "Пауза" else "Слушать"
            if (it.text.toString() != value) it.text = value
            if (it.contentDescription != description) it.contentDescription = description
        }
        rate?.let {
            val value = speedLabel(playback.options.speedTenths)
            if (it.text.toString() != value) it.text = value
        }
    }

    override fun onDestroy() {
        if (::playback.isInitialized) playback.changed = null
        session.unregisterOnSharedPreferenceChangeListener(catalogListener)
        if (::playback.isInitialized) unbindService(connection)
        super.onDestroy()
    }

}
