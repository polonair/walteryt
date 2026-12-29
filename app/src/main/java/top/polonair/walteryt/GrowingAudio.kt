package top.polonair.walteryt

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

// Read from the downloader's file descriptor. Renaming a completed file keeps that descriptor valid.
class GrowingAudio(private val target: File, private val length: Long) : BaseDataSource(false) {
    private var input: RandomAccessFile? = null
    private var left = 0L
    private var location: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        if (dataSpec.position > length) throw IOException("Position beyond end")
        val partial = File(target.path + ".part")
        val file = try { RandomAccessFile(partial, "r") }
            catch (_: java.io.FileNotFoundException) { RandomAccessFile(target, "r") }
        input = file
        file.seek(dataSpec.position)
        left = length - dataSpec.position
        if (dataSpec.length != C.LENGTH_UNSET.toLong()) left = minOf(left, dataSpec.length)
        location = dataSpec.uri
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
        if (count == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val file = input ?: throw IOException("Closed")
        while (true) {
            val n = file.read(buffer, offset, minOf(count.toLong(), left).toInt())
            if (n > 0) {
                left -= n
                bytesTransferred(n)
                return n
            }
            try { Thread.sleep(100) }
            catch (e: InterruptedException) { throw java.io.InterruptedIOException() }
        }
    }

    override fun getUri() = location

    override fun close() {
        input?.close()
        input = null
        if (location != null) transferEnded()
        location = null
    }
}
