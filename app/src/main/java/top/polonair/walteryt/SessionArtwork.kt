package top.polonair.walteryt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.datasource.DataSourceBitmapLoader
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Callable
import java.util.concurrent.Executors

internal class SessionArtwork(private val context: Context) : BitmapLoader {
    private val worker = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    private val decoder = DataSourceBitmapLoader(context)
    private val fallback by lazy {
        Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.drawColor(Color.rgb(15, 25, 32))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(109, 239, 190)
                textSize = 148f
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
            }
            canvas.drawText("W", 160f, 212f, paint)
        }
    }

    override fun supportsMimeType(mimeType: String) = decoder.supportsMimeType(mimeType)
    override fun decodeBitmap(data: ByteArray) = decoder.decodeBitmap(data)

    fun uri(item: Episode): Uri = Uri.Builder().scheme("walteryt").authority("cover")
        .appendPath(item.accountId).appendPath(item.videoId).build()

    override fun loadBitmap(uri: Uri) = worker.submit(Callable<Bitmap> {
        runCatching { cover(uri) }.getOrNull() ?: fallback
    })

    private fun cover(uri: Uri): Bitmap? {
        val (account, video) = uri.pathSegments
        if (BuildConfig.DEBUG || !video.matches(Regex("[A-Za-z0-9_-]{11}"))) return null
        val prefs = context.session
        if (prefs.getBoolean("expired", false) || prefs.getString("channel", null) != account) return null
        return EpisodeArtworkCache.get(context, video)
    }

    fun close() { worker.shutdown() }
}
