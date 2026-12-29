package top.polonair.walteryt

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal const val MINUTE = 60_000L
internal const val HOUR = 60 * MINUTE

internal fun retryAfter(header: String?, now: Long): Long {
    val value = header?.trim() ?: return 0
    value.toLongOrNull()?.let {
        if (it < 0 || it > (Long.MAX_VALUE - now) / 1000L) return 0
        return now + it * 1000L
    }
    return runCatching {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrDefault(0).takeIf { it > now } ?: 0
}

internal fun autoInterval(rows: List<Episode>, now: Long, pending: Int): Long {
    val dates = rows.map { it.publishedMs }.filter { it > 0 && it in (now - 168 * HOUR)..now }
    val spacing = if (dates.isEmpty()) 24 * HOUR / pending.coerceAtLeast(1)
        else (now - dates.min()) / dates.size
    return maxOf(5 * MINUTE, spacing / 2)
}

enum class Refusal { ITEM, LOGIN, LIMIT, SERVER }

internal fun httpProblem(site: String, code: Int, header: String?, now: Long = System.currentTimeMillis()): AudioProblem {
    val until = retryAfter(header, now)
    val kind = when {
        code == 429 -> Refusal.LIMIT
        code in 500..599 || until > now -> Refusal.SERVER
        code == 401 -> Refusal.LOGIN
        else -> Refusal.ITEM
    }
    return AudioProblem("$site · HTTP $code", kind, until)
}

internal data class Pause(val item: Long, val global: Long, val logins: Int)

internal fun refusalPause(problem: AudioProblem, now: Long, previousLogins: Int): Pause {
    val logins = if (problem.kind == Refusal.LOGIN) previousLogins + 1 else 0
    val global = when {
        problem.kind == Refusal.LIMIT -> now + HOUR
        problem.kind == Refusal.SERVER -> now + 5 * MINUTE
        else -> 0L
    }
    return Pause(now + 30 * MINUTE, maxOf(global, problem.until), logins.coerceAtMost(7))
}

internal fun deadline(global: Long, item: Long, automatic: Long, manual: Boolean) =
    maxOf(global, item, if (manual) 0L else automatic)

// Only the rejected episode waits 30 minutes. Slow down successive player refusals.
internal fun nextLoginAttempt(now: Long, consecutive: Int): Long =
    now + minOf(5 * MINUTE, 5000L shl (consecutive - 1).coerceIn(0, 6))

internal fun legacyLoginPause(reason: String) =
    reason.endsWith("YouTube требует проверки пользователя") ||
    reason.endsWith("YouTube требует входа для воспроизведения. Подписки доступны отдельно")
