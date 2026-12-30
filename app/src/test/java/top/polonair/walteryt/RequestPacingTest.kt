package top.polonair.walteryt

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RequestPacingTest {
    private val now = 200 * HOUR
    private fun row(age: Long) = Episode("user", "video", "Test", "Test", now - age, 60000)

    @Test fun automaticStartsUseOneMinuteAndPreserveRefusals() {
        val next = nextAutomaticStart(now)
        assertEquals(now + 60000L, next)
        assertEquals(next, migrateAutomaticStart(now + 10 * MINUTE, now, 0))
        assertEquals(now + 5000L, migrateAutomaticStart(now + 5000L, now, 0))
        assertEquals(0L, migrateAutomaticStart(0L, now, 0))
        assertEquals(now + 5 * MINUTE, migrateAutomaticStart(now + 5 * MINUTE, now, 7))
        assertEquals(now + HOUR, deadline(now + HOUR, 0, next, false))
    }

    private fun login(reason: String): AudioProblem {
        val response = JSONObject().put("playabilityStatus",
            JSONObject().put("status", "LOGIN_REQUIRED").put("reason", reason))
        return assertThrows(AudioProblem::class.java) { PublicAudio.select(row(0), response) }
    }

    @Test fun loginRefusalsOnlyPostponeTheRejectedItem() {
        val error = login("Sign in")
        val first = refusalPause(error, now, 0)
        assertEquals(now + 30 * MINUTE, first.item)
        assertEquals(0L, first.global)
        assertEquals(0L, refusalPause(error, now, first.logins).global)
        val challenge = refusalPause(login("Confirm you're not a bot"), now, 0)
        assertEquals(0L, challenge.global)
        assertEquals(now + 30 * MINUTE, challenge.item)
        assertEquals(now + 5000L, nextLoginAttempt(now, challenge.logins))
        assertEquals(now + 10000L, nextLoginAttempt(now, 2))
        assertEquals(now + 5 * MINUTE, nextLoginAttempt(now, 100))
    }

    @Test fun skippedLongItemDoesNotBlockTheWindowOrChangeQueueOrder() {
        val long = row(1).copy(durationMs = 4 * HOUR)
        val next = row(2).copy(videoId = "second")
        val rows = listOf(long, next)
        val window = AudioWindow()
        assertEquals(listOf(long), window.downloads(rows))
        assertEquals(next, window.downloads(rows) { it == long }.first())
        assertEquals(rows, window.downloads(rows) { true })
        assertEquals(listOf(long), window.downloads(rows))
    }

    @Test fun migrateOnlyOldPlayerLoginPauses() {
        assertTrue(legacyLoginPause("TV · YouTube требует проверки пользователя"))
        assertTrue(legacyLoginPause("VISION · YouTube требует входа для воспроизведения. Подписки доступны отдельно"))
        assertFalse(legacyLoginPause("Плеер YouTube · HTTP 429"))
        assertFalse(legacyLoginPause("Аудиосервер · HTTP 503"))
    }

    @Test fun explicitServerDelayWins() {
        val response = httpProblem("test", 429, "7200", now)
        assertEquals(now + 2 * HOUR, refusalPause(response, now, 0).global)
        assertEquals(now + HOUR, refusalPause(httpProblem("test", 429, null, now), now, 0).global)
        assertEquals(60000L, retryAfter("Thu, 01 Jan 1970 00:01:00 GMT", 0))
        assertEquals(0L, retryAfter("invalid", now))
    }

    @Test fun manualSelectionRespectsServerAndItemLimits() {
        assertEquals(20L, deadline(20, 10, 30, true))
        assertEquals(20L, deadline(10, 20, 30, true))
        assertEquals(30L, deadline(20, 10, 30, false))
    }
}
