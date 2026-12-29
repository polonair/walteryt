package top.polonair.walteryt

import org.junit.Assert.*
import org.junit.Test

class UpdateTest {
    @Test fun versionCodeMustIncrease() {
        assertTrue(isUpgrade(1, 2))
        assertFalse(isUpgrade(2, 2))
        assertFalse(isUpgrade(2, 1))
    }

    private val release = Release(2, "0.1.1", 28, 3,
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", true)

    @Test fun compatibleStableOnly() {
        assertTrue(release.available(1, 28))
        assertFalse(release.available(1, 27))
        assertFalse(release.copy(stable = false).available(1, 35))
    }

    @Test fun rejectWrongPackageVersionOrSigner() {
        release.verifyPackage("a", "a", 2, true)
        assertThrows(IllegalArgumentException::class.java) { release.verifyPackage("b", "a", 2, true) }
        assertThrows(IllegalArgumentException::class.java) { release.verifyPackage("a", "a", 1, true) }
        assertThrows(IllegalArgumentException::class.java) { release.verifyPackage("a", "a", 2, false) }
    }

    @Test fun verifyBytes() {
        val file = java.io.File.createTempFile("update", ".apk")
        try {
            release.save("abc".byteInputStream(), file) { assertEquals(100, it) }
            for (bad in listOf("ab", "abd", "abcd")) {
                assertThrows(IllegalArgumentException::class.java) {
                    release.save(bad.byteInputStream(), file) {}
                }
            }
        } finally { file.delete() }
    }
}
