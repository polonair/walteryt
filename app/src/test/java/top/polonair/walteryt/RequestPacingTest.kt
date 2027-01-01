package top.polonair.walteryt

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RequestPacingTest {
    private val now = 200 * HOUR
    private fun row(age: Long) = Episode("user", "video", "Test", "Test", now - age, 60000)

    @Test fun automaticPauseStartsAtCompletionAndPreservesRefusals() {
        val started = now - 10 * MINUTE
        val next = nextAutomaticStart(started + 10 * MINUTE)
        assertEquals(now + 60000L, next)
        assertEquals(next, migrateAutomaticStart(now + 10 * MINUTE, now))
        assertEquals(now + 5000L, migrateAutomaticStart(now + 5000L, now))
        assertEquals(0L, migrateAutomaticStart(0L, now))
        assertEquals(now + HOUR, deadline(now + HOUR, 0, next, false))
    }

    private fun login(reason: String): AudioProblem {
        val response = JSONObject().put("playabilityStatus",
            JSONObject().put("status", "LOGIN_REQUIRED").put("reason", reason))
        return assertThrows(AudioProblem::class.java) { PublicAudio.select(row(0), response) }
    }

    @Test fun loginRefusalsOnlyPostponeTheRejectedItem() {
        val error = login("Sign in")
        val first = refusalPause(error, now)
        assertEquals(now + 30 * MINUTE, first.item)
        assertEquals(0L, first.global)
        assertEquals(0L, refusalPause(error, now + MINUTE).global)
        val challenge = refusalPause(login("Confirm you're not a bot"), now)
        assertEquals(0L, challenge.global)
        assertEquals(now + 30 * MINUTE, challenge.item)
        assertEquals(now + MINUTE, challenge.automatic)
    }

    @Test fun repeatedPageChallengesPauseAutomaticDownloads() {
        val page = System.getenv("CHALLENGE_PAGE")
            ?: """ytInitialPlayerResponse={"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Confirm you are not a bot"}};"""
        val response = requireNotNull(GuestPage.parse(page).initial)
        val problem = assertThrows(AudioProblem::class.java) { PublicAudio.select(row(0), response) }
        assertEquals(Refusal.CHALLENGE, problem.kind)
        val second = refusalPause(problem, now + MINUTE, now)
        assertEquals(now + 31 * MINUTE, second.automatic)
        assertEquals(0L, deadline(second.global, 0, second.automatic, true))
        assertEquals(now + MINUTE, refusalPause(login("Sign in"), now, now - MINUTE).automatic)
        assertEquals(now + MINUTE, refusalPause(problem, now, now - HOUR - 1).automatic)
    }

    @Test fun networkOutageBacksOffWithoutBlockingManualSelection() {
        for ((count, minutes) in listOf(2, 5, 15, 15).withIndex()) {
            val until = networkRetryAt(now, count)
            assertEquals(now + minutes * MINUTE, deadline(0, 0, until, false))
            assertEquals(0L, deadline(0, 0, until, true))
            assertEquals(now + HOUR, deadline(now + HOUR, 0, until, true))
        }
    }

    @Test fun failedEpisodeWaitsWhileNextStartsOneMinuteAfterFailure() {
        val failed = row(1).copy(durationMs = 4 * HOUR)
        val next = row(2).copy(videoId = "second")
        val rows = listOf(failed, next)
        val pause = refusalPause(AudioProblem("invalid audio"), now)
        fun eligible(at: Long) = AudioWindow().downloads(rows) { it == failed && at < pause.item }
            .firstOrNull { deadline(pause.global, if (it == failed) pause.item else 0L,
                pause.automatic, false) <= at }
        assertNull(eligible(now + MINUTE - 1))
        assertEquals(next, eligible(now + MINUTE))
        assertEquals(next, eligible(now + 30 * MINUTE - 1))
        assertEquals(failed, eligible(now + 30 * MINUTE))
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
        assertEquals(now + 2 * HOUR, refusalPause(response, now).global)
        assertEquals(now + HOUR, refusalPause(httpProblem("test", 429, null, now), now).global)
        assertEquals(60000L, retryAfter("Thu, 01 Jan 1970 00:01:00 GMT", 0))
        assertEquals(0L, retryAfter("invalid", now))
    }

    @Test fun manualSelectionRespectsServerAndItemLimits() {
        assertEquals(20L, deadline(20, 10, 30, true))
        assertEquals(20L, deadline(10, 20, 30, true))
        assertEquals(30L, deadline(20, 10, 30, false))
    }
}
