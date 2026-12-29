package top.polonair.walteryt

import java.net.SocketException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NetworkIssueTest {
    @Test fun dnsSwitchesOncePerScan() {
        val endpoint = CatalogEndpoint()
        val calls = mutableListOf<String>()
        repeat(2) {
            endpoint.read { host ->
                calls.add(host)
                if (host == "youtube.googleapis.com") throw UnknownHostException()
            }
        }
        assertEquals(listOf("youtube.googleapis.com", "www.googleapis.com", "www.googleapis.com"), calls)
    }

    @Test fun noFallbackForCertificateOrHttpErrors() {
        val endpoint = CatalogEndpoint()
        val error = SSLHandshakeException("private URL").apply { initCause(CertificateException()) }
        assertEquals(NetworkIssue.TRUST, networkIssue(error))
        assertFalse(networkIssue(error)!!.retry)
        assertThrows(SSLHandshakeException::class.java) { endpoint.read { throw error } }
        assertEquals("youtube.googleapis.com", endpoint.host)
        assertNull(networkIssue(ApiFailure(403, "quotaExceeded")))
    }

    @Test fun temporaryHandshakeFailureRetriesSameRequest() = runBlocking {
        var count = 0
        val result = retryConnection({ issue, seconds ->
            assertEquals(NetworkIssue.TLS_RESET, issue)
            assertEquals(3, seconds)
        }) {
            if (++count == 1) throw SSLHandshakeException("secret").apply { initCause(SocketException()) }
            42
        }
        assertEquals(42, result)
        assertEquals(2, count)
    }
}
