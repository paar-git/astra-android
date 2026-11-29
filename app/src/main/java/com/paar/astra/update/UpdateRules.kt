package com.paar.astra.update

import com.paar.astra.data.ReleaseManifest
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Pure rules for in-app updates from the VPS (unit-tested, no Android types). */
object UpdateRules {
    private val FILE_NAME = Regex("^astra-android-\\d+\\.\\d+\\.\\d+\\.apk$")
    private val VERSION = Regex("^\\d+\\.\\d+\\.\\d+$")
    private val SHA256 = Regex("^[0-9a-fA-F]{64}$")

    /** Larger than any real Astra APK; protects the head unit's small storage from a bad manifest. */
    const val MAX_APK_BYTES = 200L * 1024 * 1024

    /** Only `astra-android-<x.y.z>.apk`: nothing else is ever requested or written. */
    fun isValidFileName(name: String): Boolean = FILE_NAME.matches(name)

    fun isNewer(availableVersionCode: Long, installedVersionCode: Long): Boolean = availableVersionCode > installedVersionCode

    /** A manifest we are willing to act on: sane name, version, hash and size. */
    fun isUsable(m: ReleaseManifest): Boolean =
        isValidFileName(m.file) &&
            VERSION.matches(m.version) &&
            SHA256.matches(m.sha256) &&
            m.versionCode > 0 &&
            m.size in 1..MAX_APK_BYTES

    /** The release to offer, or null if [m] is unusable or not newer than what is installed. */
    fun offer(m: ReleaseManifest?, installedVersionCode: Long): ReleaseManifest? =
        m?.takeIf { isUsable(it) && isNewer(it.versionCode, installedVersionCode) }

    /** Whether a check is due: never checked, the clock went backwards, or [minGapMs] passed. */
    fun isDue(nowMs: Long, lastCheckMs: Long, minGapMs: Long): Boolean =
        lastCheckMs <= 0 || nowMs < lastCheckMs || nowMs - lastCheckMs >= minGapMs

    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(file: File): String = file.inputStream().use { sha256Hex(it) }

    /** The downloaded file is exactly the published one: same size and SHA-256 (case-insensitive hex). */
    fun matches(file: File, size: Long, sha256: String): Boolean =
        file.isFile && file.length() == size && SHA256.matches(sha256) && sha256Hex(file).equals(sha256, ignoreCase = true)

    /** 0..100 for the progress line, or null while the size is unknown. */
    fun percent(done: Long, total: Long): Int? = if (total <= 0) null else ((done.coerceIn(0, total) * 100) / total).toInt()
}
