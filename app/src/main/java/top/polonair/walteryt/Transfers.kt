package top.polonair.walteryt

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class NetworkMode { WIFI, ANY, MANUAL }
enum class Connection { NONE, WIFI, MOBILE }
enum class Permission { ALLOWED, ASK, WAIT }

fun NetworkMode.permission(network: Connection, manual: Boolean, consent: Boolean): Permission = when {
    network == Connection.NONE -> Permission.WAIT
    this == NetworkMode.MANUAL && !manual -> Permission.WAIT
    this != NetworkMode.WIFI || network == Connection.WIFI -> Permission.ALLOWED
    !manual -> Permission.WAIT
    consent -> Permission.ALLOWED
    else -> Permission.ASK
}

internal fun URI.isAudioServer() = scheme == "https" && host?.endsWith(".googlevideo.com") == true &&
    userInfo == null && port in setOf(-1, 443) && rawFragment == null

data class AudioSource(val url: URL, val length: Long, val etag: String?,
                       val revision: String = requireNotNull(etag), val resumable: Boolean = true,
                       val userAgent: String? = null) {
    init { require(length > 0 && (etag == null || etag.matches(Regex("\"[a-zA-Z0-9._-]+\"")))) }

    class Response(input: InputStream, val endExclusive: Long, private val connection: HttpURLConnection) :
        java.io.FilterInputStream(input) {
        override fun close() {
            try { super.close() } finally { connection.disconnect() }
        }
    }

    private var endpoint = url

    internal fun open(offset: Long, connect: (URL) -> HttpURLConnection = {
        it.openConnection() as HttpURLConnection
    }): Response {
        val end = if (userAgent != null && length - offset > 4L * 1024 * 1024)
            offset + 4L * 1024 * 1024 else length
        var current = endpoint
        val visited = mutableSetOf(current.toExternalForm())
        for (hop in 0..5) {
            val connection = connect(current)
            try {
                connection.instanceFollowRedirects = false
                userAgent?.let { connection.setRequestProperty("User-Agent", it) }
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (offset > 0 || end < length) {
                    connection.setRequestProperty("Range", if (end == length) "bytes=$offset-" else "bytes=$offset-${end - 1}")
                    etag?.let { connection.setRequestProperty("If-Range", it) }
                }
                val status = connection.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location")
                    val next = runCatching {
                        val base = current.toURI()
                        require(base.isAudioServer() && etag == null && !location.isNullOrBlank())
                        base.resolve(location).takeIf { it.isAudioServer() }?.toURL()
                    }.getOrNull() ?: throw AudioProblem("Аудиосервер · недопустимое перенаправление HTTP $status")
                    if (hop == 5 || !visited.add(next.toExternalForm()))
                        throw AudioProblem("Аудиосервер · повторное перенаправление HTTP $status")
                    connection.disconnect()
                    current = next
                    continue
                }
                if (status !in setOf(200, 206)) throw httpProblem("Аудиосервер", status, connection.getHeaderField("Retry-After"))
                if (etag == null && !connection.contentType.orEmpty().substringBefore(';').trim().let {
                        it in setOf("audio/webm", "audio/mp4", "application/octet-stream")
                    }) throw AudioProblem("Сервер не вернул аудио")
                val actualEnd = if (status == 200) length else end
                if ((etag != null && connection.getHeaderField("ETag") != etag) ||
                    (connection.contentLengthLong >= 0 && connection.contentLengthLong != actualEnd - offset) ||
                    (status == 200 && offset != 0L) ||
                    (status == 206 && connection.getHeaderField("Content-Range") != "bytes $offset-${end - 1}/$length")) {
                    throw IOException("Unconfirmed audio revision or range")
                }
                return Response(connection.inputStream, actualEnd, connection).also { endpoint = current }
            } catch (e: Exception) {
                connection.disconnect()
                throw e
            }
        }
        throw AudioProblem("Аудиосервер · слишком много перенаправлений")
    }
}

// One shared lane per process. A cancelled operation releases it only after closing the stream.
class Transfers {
    companion object { private val lane = Mutex() }

    internal suspend fun download(source: AudioSource, target: File, validate: (File) -> Unit = {},
                         notice: suspend (NetworkIssue, Int) -> Unit = { _, _ -> }, progress: (Long) -> Unit = {}) =
        withContext(Dispatchers.IO) {
            lane.withLock {
                val dir = requireNotNull(target.parentFile)
                dir.mkdirs()
                val part = File(dir, target.name + ".part")
                val revision = File(dir, target.name + ".revision")
                val expected = "${source.etag ?: source.revision}:${source.length}"
                if (source.etag == null && (!source.resumable || !revision.exists() || revision.readText() != expected)) {
                    Files.deleteIfExists(part.toPath())
                    Files.deleteIfExists(revision.toPath())
                }
                if (revision.exists() && revision.readText() != expected) throw IOException("Different track")
                if (!revision.exists()) {
                    if (part.exists()) throw IOException("Unknown partial file")
                    revision.writeText(expected)
                }
                var offset = part.length()
                if (offset > source.length) throw IOException("Invalid partial length")
                while (offset < source.length) {
                    ensureActive()
                    retryConnection(notice) { source.open(offset) }.use { input ->
                        part.outputStreamAppend().use { out ->
                            val bytes = ByteArray(32768)
                            while (offset < input.endExclusive) {
                                ensureActive()
                                val n = input.read(bytes, 0, minOf(bytes.size.toLong(), input.endExclusive - offset).toInt())
                                if (n < 0) throw EOFException()
                                out.write(bytes, 0, n)
                                offset += n
                                progress(offset)
                            }
                            out.fd.sync()
                        }
                    }
                }
                ensureActive()
                try { validate(part) } catch (e: AudioProblem) {
                    part.delete()
                    revision.delete()
                    throw e
                }
                ensureActive()
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                revision.delete()
                target
            }
        }

    private fun File.outputStreamAppend() = java.io.FileOutputStream(this, true)
}
