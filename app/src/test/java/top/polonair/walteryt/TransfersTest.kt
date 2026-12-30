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
    @Test fun slowTransfersShrinkAndFastTransfersGrowWithinBounds() {
        val plan = RangePlan()
        assertEquals(524288L, plan.size)
        assertFalse(plan.slow(1024, 3999))
        assertTrue(plan.slow(32000, 4000))
        repeat(8) { plan.complete(32000, 4000) }
        assertEquals(65536L, plan.size)
        repeat(10) { plan.complete(plan.size, 500) }
        assertEquals(4194304L, plan.size)
    }

    @Test fun shortTracksAndFinalChunksHaveExplicitBounds() {
        val source = mediaSource().copy(length = 300000)
        for ((start, expected) in listOf(0L to "bytes=0-149999", 150000L to "bytes=150000-299999")) {
            val reply = Reply(source.url, 403)
            assertThrows(AudioProblem::class.java) { source.open(start) { reply } }
            assertEquals(expected, reply.getRequestProperty("Range"))
        }
    }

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
            assertEquals(listOf(0, 524288, 1572864, 3670016), offsets.toList())
            assertArrayEquals(data, actual.readBytes())
        } finally {
            server.close()
            executor.shutdownNow()
            dir.deleteRecursively()
        }
    }

    private class Reply(endpoint: URL, val code: Int, val location: String? = null) :
        java.net.HttpURLConnection(endpoint) {
        var closed = false
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = code
        override fun getHeaderField(name: String?) = when (name) {
            "Location" -> location
            "Content-Range" -> if (getRequestProperty("Range") == "bytes=0-4194303")
                "bytes 0-4194303/9881114" else "bytes 4194304-8388607/9881114"
            else -> null
        }
        override fun getContentType() = "audio/mp4"
        override fun getContentLengthLong() = 4194304L
        override fun getInputStream() = byteArrayOf(1).inputStream()
    }

    private fun mediaSource() = AudioSource(URL("https://a.googlevideo.com/audio"),
        9881114L, null, "139:123", true, PlayerProfile.VISION.agent)

    @Test fun followsCdnChainAndReusesFinalEndpointForNextRange() {
        for (code in listOf(301, 302, 303, 307, 308)) {
            val source = mediaSource()
            val replies = mutableListOf<Reply>()
            val connect: (URL) -> Reply = { url ->
                when (replies.size) {
                    0 -> Reply(url, 302, "https://b.googlevideo.com/first")
                    1 -> Reply(url, code, "/second?part=1")
                    else -> Reply(url, 206)
                }.also { replies.add(it) }
            }
            source.open(0, 4194304, connect).use { assertEquals(4194304L, it.endExclusive) }
            source.open(4194304, 4194304, connect).close()
            assertEquals(4, replies.size)
            replies.forEachIndexed { index, reply ->
                assertTrue(reply.closed)
                assertFalse(reply.instanceFollowRedirects)
                assertEquals(if (index < 3) "bytes=0-4194303" else "bytes=4194304-8388607",
                    reply.getRequestProperty("Range"))
                assertEquals(PlayerProfile.VISION.agent, reply.getRequestProperty("User-Agent"))
                assertNull(reply.getRequestProperty("Authorization"))
                if (index >= 2) assertEquals("https://b.googlevideo.com/second?part=1", reply.url.toString())
            }
        }
    }

    @Test fun rejectsUnsafeMissingOrLoopingRedirects() {
        for (location in listOf(null, "/audio", "http://b.googlevideo.com/",
                "https://a.googlevideo.com.example.org/", "https://user@b.googlevideo.com/",
                "https://b.googlevideo.com:8443/", "https://127.0.0.1/")) {
            var calls = 0
            assertThrows(AudioProblem::class.java) {
                mediaSource().open(0) { calls++; Reply(it, 302, location) }
            }
            assertEquals(1, calls)
        }
        var hops = 0
        assertThrows(AudioProblem::class.java) {
            mediaSource().open(0) { Reply(it, 302, "/step${++hops}") }
        }
        assertEquals(6, hops)
    }
}
