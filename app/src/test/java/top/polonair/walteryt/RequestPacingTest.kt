package top.polonair.walteryt

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RequestPacingTest {
    private val now = 200 * HOUR
    private fun row(age: Long) = Episode("user", "video", "Test", "Test", now - age, 60000)

    @Test fun publicationRateAndMinimum() {
        assertEquals(5 * MINUTE, autoInterval(listOf(row(1)), now, 1))
        assertEquals(HOUR, autoInterval(listOf(row(4 * HOUR), row(HOUR), row(169 * HOUR)), now, 1))
        assertEquals(6 * HOUR, autoInterval(emptyList(), now, 2))
    }

    private fun login(reason: String): AudioProblem {
        val response = JSONObject().put("playabilityStatus",
            JSONObject().put("status", "LOGIN_REQUIRED").put("reason", reason))
        return assertThrows(AudioProblem::class.java) { PublicAudio.select(row(0), response) }
    }

    @Test fun localRefusalThenGlobalPause() {
        val error = login("Sign in")
        val first = refusalPause(error, now, 0)
        assertEquals(now + 30 * MINUTE, first.item)
        assertEquals(0L, first.global)
        assertEquals(now + HOUR, refusalPause(error, now, first.logins).global)
        assertEquals(now + HOUR, refusalPause(login("Confirm you're not a bot"), now, 0).global)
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
