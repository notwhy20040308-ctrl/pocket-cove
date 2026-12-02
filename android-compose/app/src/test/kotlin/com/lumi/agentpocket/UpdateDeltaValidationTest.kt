package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class UpdateDeltaValidationTest {
    private fun fixture(): File {
        val input = System.getenv("POCKET_UPDATE_FIXTURE")
        assumeTrue("Set POCKET_UPDATE_FIXTURE to the output of app_delta_e2e.py", !input.isNullOrBlank())
        return File(input!!)
    }

    @Test
    fun verifiesReleaseAndRebuildsExactSignedApk() {
        val d = fixture()
        val json = JSONObject(File(d, "manifest.json").readText())
        val release = AppUpdater.parseManifest(json)!!
        val baseVersion = requireNotNull(System.getenv("POCKET_UPDATE_BASE_VERSION")).toLong()
        val root = File(d, "trusted-root.txt").readText().trim()
        val delta = UpdateDelta.offer(root, json, release, baseVersion, System.currentTimeMillis())!!.delta!!
        assertTrue(delta.bytes < release.bytes)
        val out = File.createTempFile("pocket-rebuilt", ".apk", d)
        try {
            UpdateDelta.rebuild(File(d, "installed.apk"), File(d, "target.bsdiff"), out, release.bytes)
            assertEquals(release.bytes, out.length())
            assertEquals(release.sha256, sha256(out))
            assertEquals(sha256(File(d, "target.apk")), sha256(out))
        } finally {
            out.delete()
        }
    }

    @Test
    fun rejectsTamperedClaimsAndTruncatedPatch() {
        val d = fixture()
        val json = JSONObject(File(d, "manifest.json").readText())
        val release = AppUpdater.parseManifest(json)!!
        val baseVersion = requireNotNull(System.getenv("POCKET_UPDATE_BASE_VERSION")).toLong()
        val now = System.currentTimeMillis()
        val root = File(d, "trusted-root.txt").readText().trim()
        assertNull(UpdateDelta.offer(root, json, release.copy(sha256 = "0".repeat(64)), baseVersion, now))
        assertNull(UpdateDelta.offer(root, json, release, baseVersion, Long.MAX_VALUE))
        assertNull(UpdateDelta.offer(root, json, release, baseVersion - 1, now)!!.delta)
        json.getJSONObject("signedUpdate").getJSONObject("release").put("signature", "AAAA")
        assertNull(UpdateDelta.offer(root, json, release, baseVersion, now))

        val out = File.createTempFile("pocket-bad-output", ".apk", d)
        val invalid = File.createTempFile("pocket-truncated", ".bsdiff", d)
        try {
            File(d, "target.bsdiff").inputStream().use { input ->
                invalid.writeBytes(input.readNBytes(1_024))
            }
            assertTrue(runCatching {
                UpdateDelta.rebuild(File(d, "installed.apk"), invalid, out, release.bytes)
            }.isFailure)
        } finally {
            invalid.delete()
            out.delete()
        }
    }

    private fun sha256(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                sha.update(buffer, 0, count)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
