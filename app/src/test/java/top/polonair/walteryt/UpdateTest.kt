package top.polonair.walteryt

import org.junit.Assert.*
import org.junit.Test

class UpdateTest {
    @Test fun versionCodeMustIncrease() {
        assertTrue(isUpgrade(1, 2))
        assertFalse(isUpgrade(2, 2))
        assertFalse(isUpgrade(2, 1))
    }
}
