package top.polonair.walteryt

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.io.File
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

internal object WalterUi {
    val background = Color.rgb(13, 23, 28)
    val surface = Color.rgb(19, 37, 42)
    val miniSurface = Color.rgb(16, 43, 42)
    val selected = Color.rgb(25, 59, 58)
    val mint = Color.rgb(114, 239, 189)
    val text = Color.rgb(245, 247, 247)
    val muted = Color.rgb(158, 175, 182)
    val track = Color.rgb(52, 74, 79)

    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()

    fun rounded(context: Context, color: Int, radiusDp: Int = 18) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(context, radiusDp).toFloat()
    }
}

/** Small bounded cache shared by the queue and player cover views. */
internal object EpisodeArtworkCache {
    private val worker = Executors.newSingleThreadExecutor()
    private val memory = object : LruCache<String, android.graphics.Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }

    private val failures = LruCache<String, Long>(512)
    val resolving = java.util.concurrent.atomic.AtomicInteger()

    fun show(view: ImageView, episode: Episode, placeholder: TextView, context: Context) {
        val id = episode.videoId
        if (!id.matches(Regex("[A-Za-z0-9_-]{11}"))) return
        view.tag = id
        val app = context.applicationContext
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var pending = false
        var retry: Runnable? = null
        fun bind() {
            if (view.tag == null || pending || !view.isShown || !view.getGlobalVisibleRect(android.graphics.Rect())) return
            fun apply(bitmap: android.graphics.Bitmap) {
                if (!artworkResponseMatches(view.tag as? String, id)) return
                view.setImageBitmap(bitmap)
                placeholder.visibility = android.view.View.GONE
                view.tag = null
            }
            memory.get(id)?.let { apply(it); return }
            pending = true
            worker.execute {
                val bitmap = runCatching { get(app, id) }.getOrNull()
                handler.post {
                    if (!view.isAttachedToWindow) {
                        pending = false
                        return@post
                    }
                    if (bitmap != null) apply(bitmap)
                    else {
                        val delay = (failures.get(id) ?: 0L) - android.os.SystemClock.elapsedRealtime()
                        retry = Runnable { pending = false; bind() }
                        view.postDelayed(requireNotNull(retry), delay.coerceAtLeast(2000))
                    }
                }
            }
        }
        view.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            val scroll = android.view.ViewTreeObserver.OnScrollChangedListener { bind() }
            override fun onViewAttachedToWindow(v: android.view.View) {
                v.viewTreeObserver.addOnScrollChangedListener(scroll)
                v.post { bind() }
            }
            override fun onViewDetachedFromWindow(v: android.view.View) {
                retry?.let { v.removeCallbacks(it) }
                pending = false
                v.viewTreeObserver.removeOnScrollChangedListener(scroll)
            }
        })
    }

    private var offlineUntil = 0L

    @Synchronized fun get(context: Context, id: String): android.graphics.Bitmap? {
        memory.get(id)?.let { return it }
        val now = android.os.SystemClock.elapsedRealtime()
        if ((failures.get(id) ?: 0L) > now) return null
        val directory = File(context.noBackupFilesDir, "episode-artwork").apply { mkdirs() }
        val file = File(directory, "$id.jpg")
        for (candidate in listOf(file, File(context.cacheDir, "episode-artwork/$id.jpg"),
                File(context.cacheDir, "cover-$id.jpg"))) {
            if (!candidate.exists()) continue
            val bitmap = android.graphics.BitmapFactory.decodeFile(candidate.path) ?: continue
            if (candidate != file) candidate.renameTo(file)
            if (BuildConfig.DEBUG) android.util.Log.d("WalterArtwork", "Disk cache hit $id")
            memory.put(id, bitmap)
            return bitmap
        }
        if (resolving.get() > 0) return null
        if (now < offlineUntil) {
            failures.put(id, offlineUntil)
            return null
        }
        val result = runCatching { fetch(id, file) }
        val bitmap = result.getOrNull()
        if (bitmap != null) memory.put(id, bitmap) else {
            failures.put(id, now + 15 * MINUTE)
            if (BuildConfig.DEBUG) android.util.Log.d("WalterArtwork", "Unavailable $id")
            val code = result.exceptionOrNull()?.let { networkIssue(it)?.name } ?: "unavailable"
            if (code != "unavailable") offlineUntil = now + MINUTE
            DownloadLog.add(context, "cover $code")
        }
        return bitmap
    }

    private fun fetch(id: String, file: File): android.graphics.Bitmap? {
        val connection = URL("https://i.ytimg.com/vi/$id/mqdefault.jpg").openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 4000
            connection.readTimeout = 4000
            connection.instanceFollowRedirects = false
            if (connection.responseCode != 200) return null
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (output.size() <= 512 * 1024) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            if (bytes.size > 512 * 1024) return null
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth !in 1..640 || bounds.outHeight !in 1..480) return null
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeBytes(bytes)
                check(tmp.renameTo(file))
            }
            return bitmap
        } finally {
            connection.disconnect()
        }
    }
}

internal fun Context.episodeArtwork(episode: Episode, widthDp: Int, heightDp: Int): FrameLayout {
    val frame = FrameLayout(this).apply {
        background = WalterUi.rounded(this@episodeArtwork, WalterUi.surface, 12)
        clipToOutline = true
        contentDescription = "Обложка: ${episode.title}"
    }
    val image = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    frame.addView(image, FrameLayout.LayoutParams(-1, -1))
    val placeholder = TextView(this).apply {
        text = "♫"
        textSize = if (heightDp > 100) 56f else 25f
        setTextColor(WalterUi.mint)
        gravity = Gravity.CENTER
        background = WalterUi.rounded(this@episodeArtwork, WalterUi.surface, 12)
        importantForAccessibility = TextView.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    frame.addView(placeholder, FrameLayout.LayoutParams(-1, -1))
    EpisodeArtworkCache.show(image, episode, placeholder, this)
    frame.layoutParams = android.widget.LinearLayout.LayoutParams(WalterUi.dp(this, widthDp), WalterUi.dp(this, heightDp))
    return frame
}
