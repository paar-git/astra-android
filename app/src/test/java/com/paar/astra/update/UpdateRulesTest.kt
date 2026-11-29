package com.paar.astra.update

import com.paar.astra.data.ReleaseManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdateRulesTest {
    private val abcSha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    private fun manifest(
        versionCode: Long = 9,
        version: String = "0.1.9",
        file: String = "astra-android-0.1.9.apk",
        sha256: String = abcSha,
        size: Long = 3,
    ) = ReleaseManifest(version, versionCode, file, sha256, size, "notes")

    @Test
    fun fileNamesAreStrict() {
        assertTrue(UpdateRules.isValidFileName("astra-android-0.1.9.apk"))
        assertTrue(UpdateRules.isValidFileName("astra-android-10.20.300.apk"))
        listOf(
            "", "astra-android-0.1.apk", "astra-android-0.1.9.APK", "astra-android-0.1.9.apk.exe",
            "../astra-android-0.1.9.apk", "astra-android-0.1.9.apk/..", "dir/astra-android-0.1.9.apk",
            "astra-android-0.1.9-debug.apk", "astra-android-v0.1.9.apk", "astra-android-0.1.9.apk\n",
            "other-0.1.9.apk", "astra-android-0.1.x.apk", "astra-android-٠.١.٩.apk",
        ).forEach { assertFalse("accepted \"$it\"", UpdateRules.isValidFileName(it)) }
    }

    @Test
    fun versionComparisonUsesVersionCode() {
        assertTrue(UpdateRules.isNewer(9, 8))
        assertFalse(UpdateRules.isNewer(9, 9))
        assertFalse(UpdateRules.isNewer(8, 9))
        // Large CI run numbers compare numerically, not as strings.
        assertTrue(UpdateRules.isNewer(100, 99))
    }

    @Test
    fun offerOnlyUsableNewerReleases() {
        assertEquals(manifest(), UpdateRules.offer(manifest(), installedVersionCode = 8))
        assertNull(UpdateRules.offer(manifest(), installedVersionCode = 9))
        assertNull(UpdateRules.offer(null, 1))
        assertNull(UpdateRules.offer(manifest(file = "evil.apk"), 1))
        assertNull(UpdateRules.offer(manifest(sha256 = "abc"), 1))
        assertNull(UpdateRules.offer(manifest(sha256 = "z".repeat(64)), 1))
        assertNull(UpdateRules.offer(manifest(size = 0), 1))
        assertNull(UpdateRules.offer(manifest(size = UpdateRules.MAX_APK_BYTES + 1), 1))
        assertNull(UpdateRules.offer(manifest(version = "0.1.9<b>"), 1))
        assertNull(UpdateRules.offer(manifest(versionCode = 0), 0))
        assertTrue(UpdateRules.isUsable(manifest(sha256 = abcSha.uppercase())))
    }

    @Test
    fun checksAreDueByWallClock() {
        val sixHours = 6 * 60 * 60 * 1000L
        assertTrue(UpdateRules.isDue(nowMs = 1_000, lastCheckMs = 0, minGapMs = sixHours))
        assertFalse(UpdateRules.isDue(nowMs = 1_000 + sixHours - 1, lastCheckMs = 1_000, minGapMs = sixHours))
        assertTrue(UpdateRules.isDue(nowMs = 1_000 + sixHours, lastCheckMs = 1_000, minGapMs = sixHours))
        assertTrue("clock moved backwards", UpdateRules.isDue(nowMs = 500, lastCheckMs = 1_000, minGapMs = sixHours))
    }

    @Test
    fun sha256Verification() {
        val f = File.createTempFile("astra-update", ".apk")
        try {
            f.writeText("abc")
            assertEquals(abcSha, UpdateRules.sha256Hex(f))
            assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                UpdateRules.sha256Hex(ByteArray(0).inputStream()),
            )
            assertTrue(UpdateRules.matches(f, 3, abcSha))
            assertTrue(UpdateRules.matches(f, 3, abcSha.uppercase()))
            assertFalse("wrong size", UpdateRules.matches(f, 4, abcSha))
            assertFalse("wrong hash", UpdateRules.matches(f, 3, "0".repeat(64)))
            assertFalse("malformed hash", UpdateRules.matches(f, 3, abcSha.take(63)))
            f.writeText("abd")
            assertFalse("tampered", UpdateRules.matches(f, 3, abcSha))
        } finally {
            f.delete()
        }
        assertFalse("missing file", UpdateRules.matches(f, 3, abcSha))
    }

    @Test
    fun downloadPercent() {
        assertNull(UpdateRules.percent(10, 0))
        assertEquals(0, UpdateRules.percent(0, 200))
        assertEquals(50, UpdateRules.percent(100, 200))
        assertEquals(100, UpdateRules.percent(200, 200))
        assertEquals(100, UpdateRules.percent(300, 200))
        assertEquals(99, UpdateRules.percent(199, 200))
    }
}
