package top.polonair.walteryt

import org.junit.Assert.*
import org.junit.Test

class PlaybackPolicyTest {
    @Test fun linkUsesWholeSeconds() {
        assertEquals("https://www.youtube.com/watch?v=0123456789a&t=2052s", youtubeLink("0123456789a", 2052999))
        assertNull(youtubeLink("episode-1", 0))
    }

    @Test fun limitsAndPauseThreshold() {
        assertEquals(9999L, resumeAt(9999, 299999))
        assertEquals(4999L, resumeAt(9999, 300000))
        assertEquals(0L, resumeAt(3000, 300001))
        for (speed in 5..30) {
            val options = PlaybackOptions(speed, 5, 60)
            assertEquals(0L, options.seek(2000, 90000, false))
            assertEquals(90000L, options.seek(50000, 90000, true))
        }
        assertThrows(IllegalArgumentException::class.java) { PlaybackOptions(31) }
        assertThrows(IllegalArgumentException::class.java) { PlaybackOptions(backSeconds = 4) }
        assertThrows(IllegalArgumentException::class.java) { PlaybackOptions(aheadSeconds = 61) }
    }

    @Test fun timerIsOneShot() {
        val timer = SleepTimer()
        assertFalse(timer.consume(1, true))
        timer.set(0, 2)
        assertFalse(timer.consume(500, false))
        assertTrue(timer.consume(500, true))
        assertFalse(timer.consume(501, true))
        for (minutes in listOf(5, 120)) {
            timer.set(minutes, 10)
            assertFalse(timer.consume(minutes * 60000L + 9, true))
            assertTrue(timer.consume(minutes * 60000L + 10, false))
            assertFalse(timer.consume(Long.MAX_VALUE, false))
        }
    }
}
