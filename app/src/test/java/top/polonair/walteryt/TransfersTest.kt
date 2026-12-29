package top.polonair.walteryt

import com.sun.net.httpserver.HttpServer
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
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val data = ByteArray(240000) { it.toByte() }
        val offsets = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        server.executor = executor
        server.createContext("/") { exchange ->
            val start = exchange.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.dropLast(1)?.toInt() ?: 0
            offsets.add(start)
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            try {
                Thread.sleep(100)
                exchange.responseHeaders.set("ETag", "\"track\"")
                exchange.responseHeaders.set("Content-Range", "bytes $start-${data.lastIndex}/${data.size}")
                exchange.sendResponseHeaders(if (start == 0) 200 else 206, (data.size - start).toLong())
                exchange.responseBody.use { it.write(data, start, data.size - start) }
            } finally { active.decrementAndGet(); exchange.close() }
        }
        server.start()
        try {
            val src = AudioSource(URL("http://127.0.0.1:${server.address.port}/"), data.size.toLong(), "\"track\"")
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
        } finally {
            server.stop(0)
            executor.shutdownNow()
            dir.deleteRecursively()
        }
    }
}
