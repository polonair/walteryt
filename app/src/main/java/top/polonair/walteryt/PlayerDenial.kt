package top.polonair.walteryt

import org.json.JSONObject
import java.net.HttpURLConnection

// Only fixed diagnostics may leave the HTTP layer. Never display raw error bodies or headers.
internal enum class PlayerDenial(val label: String, val pauseAutomatic: Boolean = false) {
    SCOPE("Недостаточно прав OAuth (SCOPE)", true),
    PROJECT("Доступ для проекта ограничен (PROJECT)", true),
    CLIENT("Клиент не разрешён (CLIENT)", true),
    TOKEN("Токен отклонён (TOKEN)", true),
    QUOTA("Лимит запросов (QUOTA)"),
    VIDEO("Доступ к ролику ограничен (VIDEO)"),
    DENIED("Доступ запрещён без уточнения (DENIED)"),
    UNKNOWN("Причина не указана (UNKNOWN)");

    fun problem(retry: String?): AudioProblem {
        val base = httpProblem("TV · аккаунт", 403, retry)
        return SignedPlayerFailure(this, base)
    }
}

internal class SignedPlayerFailure(val denial: PlayerDenial, base: AudioProblem) :
    AudioProblem("${base.explanation} · ${denial.label}",
        if (denial == PlayerDenial.QUOTA) Refusal.LIMIT else base.kind, base.until)

internal fun signedDenial(connection: HttpURLConnection): AudioProblem {
    val body = runCatching {
        connection.errorStream?.bufferedReader()?.use { reader ->
            val text = StringBuilder()
            val block = CharArray(1024)
            while (text.length < 16384) {
                val n = reader.read(block)
                if (n <= 0) break
                text.append(block, 0, n)
            }
            text.toString()
        }
    }.getOrNull()
    return classifyDenial(body, connection.getHeaderField("WWW-Authenticate"))
        .problem(connection.getHeaderField("Retry-After"))
}

internal fun classifyDenial(body: String?, challenge: String?): PlayerDenial {
    val error = runCatching { JSONObject(body.orEmpty()).optJSONObject("error") }.getOrNull()
    val codes = mutableSetOf<String>()
    for (field in listOf("details", "errors")) {
        val entries = error?.optJSONArray(field) ?: continue
        for (i in 0 until entries.length()) {
            entries.optJSONObject(i)?.optString("reason")?.let { codes.add(it) }
        }
    }
    val message = error?.optString("message").orEmpty()
    val auth = challenge.orEmpty()
    return when {
        codes.any { it in setOf("quotaExceeded", "dailyLimitExceeded", "rateLimitExceeded", "userRateLimitExceeded", "RATE_LIMIT_EXCEEDED", "QUOTA_EXCEEDED") } ||
            error?.optString("status") == "RESOURCE_EXHAUSTED" -> PlayerDenial.QUOTA
        auth.contains("insufficient_scope", true) || "ACCESS_TOKEN_SCOPE_INSUFFICIENT" in codes ||
            message.contains("insufficient authentication scopes", true) -> PlayerDenial.SCOPE
        auth.contains("invalid_token", true) || "ACCESS_TOKEN_EXPIRED" in codes -> PlayerDenial.TOKEN
        codes.any { it in setOf("SERVICE_DISABLED", "CONSUMER_INVALID", "accessNotConfigured", "API_KEY_SERVICE_BLOCKED") } ||
            message.contains("has not been used in project", true) -> PlayerDenial.PROJECT
        codes.any { it in setOf("CLIENT_NOT_AUTHORIZED", "API_KEY_ANDROID_APP_BLOCKED", "UNAUTHORIZED_CLIENT") } ||
            message.contains("first-party clients only", true) || message.contains("only available to first-party", true) -> PlayerDenial.CLIENT
        codes.any { it in setOf("videoForbidden", "privateVideo") } -> PlayerDenial.VIDEO
        error?.optString("status") == "PERMISSION_DENIED" || "forbidden" in codes -> PlayerDenial.DENIED
        else -> PlayerDenial.UNKNOWN
    }
}
