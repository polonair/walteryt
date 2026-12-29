package top.polonair.walteryt

import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

internal enum class NetworkIssue(val label: String, val retry: Boolean) {
    DNS("DNS: адрес не найден", true),
    TRUST("TLS: сертификат не прошёл проверку", false),
    IDENTITY("TLS: сервер не подтверждён", false),
    TIMEOUT("Превышено время ожидания", true),
    RESET("Соединение прервано", true),
    TLS_RESET("TLS: соединение прервано", true),
    TLS("Ошибка соединения TLS", true)
}

// Exception messages may contain signed URLs. Expose only fixed labels and the host.
internal fun networkIssue(error: Throwable): NetworkIssue? {
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    val tls = causes.any { it is SSLException }
    return when {
        causes.any { it is CertificateException || it is CertPathValidatorException } -> NetworkIssue.TRUST
        causes.any { it is SSLPeerUnverifiedException } -> NetworkIssue.IDENTITY
        causes.any { it is UnknownHostException } -> NetworkIssue.DNS
        causes.any { it is SocketTimeoutException } -> NetworkIssue.TIMEOUT
        causes.any { it is SocketException || it is EOFException } ->
            if (tls) NetworkIssue.TLS_RESET else NetworkIssue.RESET
        tls -> NetworkIssue.TLS
        else -> null
    }
}

internal class CatalogEndpoint {
    var host = "youtube.googleapis.com"
        private set

    fun <T> read(call: (String) -> T): T {
        try {
            return call(host)
        } catch (e: UnknownHostException) {
            if (host != "youtube.googleapis.com") throw e
            host = "www.googleapis.com"
            return call(host)
        }
    }
}

internal suspend fun <T> retryConnection(
    notice: suspend (NetworkIssue, Int) -> Unit,
    call: suspend () -> T
): T {
    val waits = listOf(3, 10)
    var attempt = 0
    while (true) {
        try {
            return call()
        } catch (e: java.io.IOException) {
            val issue = networkIssue(e) ?: throw e
            if (!issue.retry || attempt == waits.size) throw e
            val seconds = waits[attempt++]
            notice(issue, seconds)
            kotlinx.coroutines.delay(seconds * 1000L)
        }
    }
}
