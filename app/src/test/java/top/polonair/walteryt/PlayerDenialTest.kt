package top.polonair.walteryt

import org.junit.Assert.*
import org.junit.Test

class PlayerDenialTest {
    @Test fun explicitScopeEvidencePausesOnlyPlayer() {
        val denial = classifyDenial("""{"error":{"status":"PERMISSION_DENIED","details":[{},
            {"reason":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}]}}""", null)
        assertEquals(PlayerDenial.SCOPE, denial)
        assertTrue(denial.pauseAutomatic)
        assertEquals(denial, classifyDenial(null, "Bearer error=\"insufficient_scope\""))
        assertEquals(PlayerDenial.TOKEN, classifyDenial(null, "Bearer error=\"invalid_token\""))
    }

    @Test fun permissionDeniedAloneDoesNotImplyScopeOrProject() {
        val denied = classifyDenial("""{"error":{"status":"PERMISSION_DENIED","message":"secret"}}""", null)
        assertEquals(PlayerDenial.DENIED, denied)
        assertFalse(denied.pauseAutomatic)
        assertFalse(denied.problem(null).explanation.contains("secret"))
        assertEquals(PlayerDenial.UNKNOWN, classifyDenial("<html>error</html>", null))
    }

    @Test fun quotaRetainsRetryAfter() {
        val error = classifyDenial("""{"error":{"errors":[{"reason":"quotaExceeded"}]}}""", null)
            .problem("7200")
        assertEquals(Refusal.LIMIT, error.kind)
        assertTrue(error.until > System.currentTimeMillis() + HOUR)
    }

    @Test fun distinguishProjectAndVideoRestrictions() {
        fun classify(code: String) = classifyDenial("""{"error":{"details":[{"reason":"$code"}]}}""", null)
        assertEquals(PlayerDenial.PROJECT, classify("SERVICE_DISABLED"))
        assertEquals(PlayerDenial.CLIENT, classify("CLIENT_NOT_AUTHORIZED"))
        assertEquals(PlayerDenial.VIDEO, classify("videoForbidden"))
        assertFalse(classify("videoForbidden").pauseAutomatic)
    }
}
