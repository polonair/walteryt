package top.polonair.walteryt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.datasource.DataSourceBitmapLoader
import com.google.common.util.concurrent.MoreExecutors
import java.io.File
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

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
        val file = File(context.cacheDir, "cover-$video.jpg")
        if (file.exists()) BitmapFactory.decodeFile(file.path)?.let { return it }
        val prefs = context.session
        if (prefs.getBoolean("expired", false) || prefs.getString("channel", null) != account) return null
        val conn = URL("https://i.ytimg.com/vi/$video/mqdefault.jpg").openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            if (conn.responseCode != 200) return null
            val bytes = ByteArray(512 * 1024)
            var size = 0
            conn.inputStream.use { input ->
                while (size < bytes.size) {
                    val count = input.read(bytes, size, bytes.size - size)
                    if (count < 0) break
                    size += count
                }
            }
            if (size == bytes.size) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, size, bounds)
            if (bounds.outWidth !in 1..640 || bounds.outHeight !in 1..480) return null
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, size) ?: return null
            runCatching { file.outputStream().use { it.write(bytes, 0, size) } }
            return bitmap
        } finally { conn.disconnect() }
    }

    fun close() { worker.shutdown() }
}
