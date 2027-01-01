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
        assertEquals(now + 10 * MINUTE, next)
        assertEquals(next, migrateAutomaticStart(now + 10 * MINUTE, now))
        assertEquals(now + 5000L, migrateAutomaticStart(now + 5000L, now))
        assertEquals(0L, migrateAutomaticStart(0L, now))
        assertEquals(now + HOUR, deadline(now + HOUR, 0, next, false))
    }

    @Test fun intervalAppliesToCompletionAndChallengeButNotManualSelection() {
        for (minutes in listOf(5, 10, 15, 30, 60)) {
            val pause = refusalPause(login("Confirm you are not a bot"), now, minutes)
            assertEquals(now + minutes * MINUTE, nextAutomaticStart(now, minutes))
            assertEquals(now + minutes * MINUTE, pause.automatic)
            assertEquals(now + 30 * MINUTE, pause.item)
            assertEquals(0L, deadline(pause.global, 0, pause.automatic, true))
        }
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
        assertEquals(now + 10 * MINUTE, challenge.automatic)
    }

    @Test fun repeatedPageChallengesOnlyDelayTheRejectedEpisode() {
        val page = System.getenv("CHALLENGE_PAGE")
            ?: """ytInitialPlayerResponse={"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Confirm you are not a bot"}};"""
        val response = requireNotNull(GuestPage.parse(page).initial)
        val problem = assertThrows(AudioProblem::class.java) { PublicAudio.select(row(0), response) }
        assertEquals(Refusal.CHALLENGE, problem.kind)
        repeat(3) { index ->
            val at = now + index * MINUTE
            val pause = refusalPause(problem, at)
            assertEquals(at + 10 * MINUTE, deadline(pause.global, 0, pause.automatic, false))
            assertEquals(at + 30 * MINUTE, pause.item)
            assertEquals(0L, deadline(pause.global, 0, pause.automatic, true))
        }
    }

    @Test fun networkOutageBacksOffWithoutBlockingManualSelection() {
        for ((count, minutes) in listOf(2, 5, 15, 15).withIndex()) {
            val until = networkRetryAt(now, count)
            assertEquals(now + minutes * MINUTE, deadline(0, 0, until, false))
            assertEquals(0L, deadline(0, 0, until, true))
            assertEquals(now + HOUR, deadline(now + HOUR, 0, until, true))
        }
    }

    @Test fun failedEpisodeWaitsWhileNextStartsTenMinutesAfterFailure() {
        val failed = row(1).copy(durationMs = 4 * HOUR)
        val next = row(2).copy(videoId = "second")
        val rows = listOf(failed, next)
        val pause = refusalPause(AudioProblem("invalid audio"), now)
        fun eligible(at: Long) = AudioWindow().downloads(rows) { it == failed && at < pause.item }
            .firstOrNull { deadline(pause.global, if (it == failed) pause.item else 0L,
                pause.automatic, false) <= at }
        assertNull(eligible(now + 10 * MINUTE - 1))
        assertEquals(next, eligible(now + 10 * MINUTE))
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
