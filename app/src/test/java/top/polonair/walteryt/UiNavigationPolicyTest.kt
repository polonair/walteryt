package top.polonair.walteryt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiNavigationPolicyTest {
    @Test fun savedAccountOpensQueueExceptWhenSettingsWereRequested() {
        assertTrue(shouldOpenQueueOnLaunch(false, true, false))
        assertFalse(shouldOpenQueueOnLaunch(false, false, false))
        assertFalse(shouldOpenQueueOnLaunch(false, true, true))
        assertFalse(shouldOpenQueueOnLaunch(true, true, false))
    }
}
