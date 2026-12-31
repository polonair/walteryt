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
    private val worker = Executors.newFixedThreadPool(3)
    private val memory = object : LruCache<String, android.graphics.Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }

    fun show(view: ImageView, episode: Episode, placeholder: TextView, context: Context) {
        val id = episode.videoId
        view.tag = id
        view.setImageDrawable(null)
        placeholder.visibility = android.view.View.VISIBLE
        if (!id.matches(Regex("[A-Za-z0-9_-]{11}"))) return
        memory.get(id)?.let {
            view.setImageBitmap(it)
            placeholder.visibility = android.view.View.GONE
            return
        }
        worker.execute {
            val bitmap = runCatching { load(context, id) }.getOrNull()
            if (BuildConfig.DEBUG) android.util.Log.d("WalterArtwork", if (bitmap == null) "Unavailable $id" else "Loaded $id")
            if (bitmap != null) memory.put(id, bitmap)
            view.post {
                if (artworkResponseMatches(view.tag as? String, id) && bitmap != null) {
                    view.setImageBitmap(bitmap)
                    placeholder.visibility = android.view.View.GONE
                }
            }
        }
    }

    private fun load(context: Context, id: String): android.graphics.Bitmap? {
        val directory = File(context.cacheDir, "episode-artwork").apply { mkdirs() }
        val file = File(directory, "$id.jpg")
        if (file.exists()) android.graphics.BitmapFactory.decodeFile(file.path)?.let {
            if (BuildConfig.DEBUG) android.util.Log.d("WalterArtwork", "Disk cache hit $id")
            return it
        }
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
            runCatching { file.outputStream().use { it.write(bytes) } }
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
