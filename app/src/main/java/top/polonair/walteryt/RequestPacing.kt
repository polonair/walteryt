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

internal val downloadIntervals = listOf(5, 10, 15, 30, 60)
internal const val DEFAULT_INTERVAL = 10

internal fun nextAutomaticStart(finishedAt: Long, minutes: Int = DEFAULT_INTERVAL) =
    finishedAt + minutes * MINUTE

internal fun migrateAutomaticStart(saved: Long, now: Long) =
    minOf(saved, nextAutomaticStart(now))

enum class Refusal { ITEM, LOGIN, CHALLENGE, LIMIT, SERVER }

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

internal data class Pause(val item: Long, val global: Long, val automatic: Long)

internal fun refusalPause(problem: AudioProblem, now: Long, minutes: Int = DEFAULT_INTERVAL): Pause {
    val global = when {
        problem.kind == Refusal.LIMIT -> now + HOUR
        problem.kind == Refusal.SERVER -> now + 5 * MINUTE
        else -> 0L
    }
    return Pause(now + 30 * MINUTE, maxOf(global, problem.until),
        nextAutomaticStart(now, minutes))
}

internal fun deadline(global: Long, item: Long, automatic: Long, manual: Boolean) =
    maxOf(global, item, if (manual) 0L else automatic)

internal fun legacyLoginPause(reason: String) =
    reason.endsWith("YouTube требует проверки пользователя") ||
    reason.endsWith("YouTube требует входа для воспроизведения. Подписки доступны отдельно")

// A failed connection says nothing about the availability of an individual episode.
internal fun networkRetryAt(now: Long, failures: Int) =
    now + when (failures) {
        0 -> 2 * MINUTE
        1 -> 5 * MINUTE
        else -> 15 * MINUTE
    }
