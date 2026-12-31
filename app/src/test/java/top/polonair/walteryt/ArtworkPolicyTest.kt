package top.polonair.walteryt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkPolicyTest {
    @Test fun delayedArtworkIsAppliedOnlyToTheEpisodeThatRequestedIt() {
        assertTrue(artworkResponseMatches("firstVideo", "firstVideo"))
        assertFalse(artworkResponseMatches("secondVideo", "firstVideo"))
        assertFalse(artworkResponseMatches(null, "firstVideo"))
    }
}
