package top.polonair.walteryt

import java.net.ServerSocket
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.Executors
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TransfersTest {
    @Test fun oneTimeConsentDoesNotChangePolicy() {
        val wifi = NetworkMode.WIFI
        assertEquals(Permission.ASK, wifi.permission(Connection.MOBILE, true, false))
        assertEquals(Permission.ALLOWED, wifi.permission(Connection.MOBILE, true, true))
        assertEquals(Permission.WAIT, wifi.permission(Connection.MOBILE, false, true))
        assertEquals(Permission.WAIT, NetworkMode.MANUAL.permission(Connection.WIFI, false, false))
        assertEquals(Permission.ALLOWED, NetworkMode.ANY.permission(Connection.MOBILE, false, false))
        assertEquals(Permission.WAIT, NetworkMode.ANY.permission(Connection.NONE, true, true))
    }

    @Test fun sequentialAndResumable() = runBlocking {
        val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        val executor = Executors.newCachedThreadPool()
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val data = ByteArray(4 * 1024 * 1024 + 1024) { it.toByte() }
        val offsets = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        executor.submit {
            while (!server.isClosed) {
                val client = server.accept()
                executor.submit {
                    client.use {
                        val input = it.getInputStream().bufferedReader()
                        val headers = generateSequence { input.readLine() }.takeWhile { line -> line.isNotEmpty() }.toList()
                        val range = headers.find { line -> line.startsWith("Range:", true) }
                        val start = range?.substringAfter("bytes=")?.substringBefore("-")?.toInt() ?: 0
                        val end = range?.substringAfterLast("-")?.toIntOrNull() ?: data.lastIndex
                        offsets.add(start)
                        peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                        try {
                            Thread.sleep(100)
                            val status = if (range == null) "200 OK" else "206 Partial Content"
                            val response = "HTTP/1.1 $status\r\nConnection: close\r\nETag: \"track\"\r\n" +
                                "Content-Range: bytes $start-$end/${data.size}\r\n" +
                                "Content-Type: audio/mp4\r\nContent-Length: ${end + 1 - start}\r\n\r\n"
                            it.getOutputStream().write(response.toByteArray())
                            it.getOutputStream().write(data, start, end + 1 - start)
                        } finally { active.decrementAndGet() }
                    }
                }
            }
        }
        try {
            val src = AudioSource(URL("http://127.0.0.1:${server.localPort}/"), data.size.toLong(), "\"track\"")
            val file = dir.resolve("first")
            val interrupted = launch {
                Transfers().download(src, file) { cancel() }
            }
            interrupted.join()
            val offset = dir.resolve("first.part").length().toInt()
            assertTrue(offset in 1 until data.size)
            assertFalse(file.exists())
            val resumed = Transfers()
            val bad = runCatching { resumed.download(src.copy(etag = "\"other\""), file) }
            assertTrue(bad.exceptionOrNull() is java.io.IOException)
            val one = async { resumed.download(src, file) }
            val two = async { resumed.download(src, dir.resolve("second")) }
            assertArrayEquals(data, one.await().readBytes())
            assertArrayEquals(data, two.await().readBytes())
            assertTrue(offset in offsets)
            assertEquals(1, peak.get())
            offsets.clear()
            val media = src.copy(etag = null, revision = "140:123", userAgent = PlayerProfile.TV.agent)
            val actual = resumed.download(media, dir.resolve("ranged"))
            assertEquals(listOf(0, 4 * 1024 * 1024), offsets.toList())
            assertArrayEquals(data, actual.readBytes())
        } finally {
            server.close()
            executor.shutdownNow()
            dir.deleteRecursively()
        }
    }
}
