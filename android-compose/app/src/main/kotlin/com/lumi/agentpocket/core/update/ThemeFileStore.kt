package com.lumi.agentpocket

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID

/**
 * Gateway-, trust-root-, and channel-isolated persistent disk store for immutable `.theme.json` files.
 *
 * Security & durability invariants (`ISS-175 / P-151 / P-16N`):
 * - Every storage path and metadata key is scoped by `gatewayIdentity + trustRootFingerprint + channel`
 *   matching [UiReleaseManager]'s trust domain so root rotation or channel switches never bleed state.
 * - Every read verifies exact raw byte length (`ref.bytes`, `<= 65,536`) and raw SHA-256 (`ref.sha256`).
 * - Writes use temp-file + fsync + atomic rename so partial writes never corrupt cached theme files.
 * - `last_good` is persisted only when explicitly confirmed displayed by the host.
 */
internal class ThemeFileStore(
    private val cacheRoot: File,
    private val kv: UiReleaseKeyValueStore,
    private val maxFilesPerChannel: Int = 8
) {
    private fun scopeHash(gatewayIdentity: String, trustRootFingerprint: String): String {
        val normGw = UiReleaseManager.normalizeGatewayIdentity(gatewayIdentity)
        val normRoot = trustRootFingerprint.trim().lowercase(Locale.ROOT).ifEmpty { "no-root" }
        return UiConfigStore.sha256Hex("$normGw:$normRoot".toByteArray(Charsets.UTF_8)).take(20)
    }

    private fun channelDir(gatewayIdentity: String, trustRootFingerprint: String, channel: ReleaseChannel): File =
        File(File(File(cacheRoot, "theme_files"), scopeHash(gatewayIdentity, trustRootFingerprint)), channel.wire)

    private fun metaPrefix(gatewayIdentity: String, trustRootFingerprint: String, channel: ReleaseChannel): String =
        "theme_file_v2|${scopeHash(gatewayIdentity, trustRootFingerprint)}|${channel.wire}"

    private fun etagKey(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        sha256: String
    ): String = "${metaPrefix(gatewayIdentity, trustRootFingerprint, channel)}|etag|${sha256.lowercase(Locale.ROOT)}"

    private fun lastGoodKey(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel
    ): String = "${metaPrefix(gatewayIdentity, trustRootFingerprint, channel)}|last_good"

    private fun fileFor(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        sha256: String
    ): File? {
        val normalized = sha256.trim().lowercase(Locale.ROOT)
        if (!SHA256_REGEX.matches(normalized)) return null
        return File(channelDir(gatewayIdentity, trustRootFingerprint, channel), "$normalized.json")
    }

    @Synchronized
    fun readVerifiedBytes(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        ref: UiThemeFileRef
    ): ByteArray? {
        if (!ref.isSupported) return null
        val file = fileFor(gatewayIdentity, trustRootFingerprint, channel, ref.sha256) ?: return null
        if (!file.isFile) return null
        val length = file.length()
        if (length != ref.bytes.toLong() || length !in 1L..UiThemeFileRef.MAX_BYTES.toLong()) {
            return null
        }
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (!verifyRawBytes(bytes, ref)) return null
        return bytes
    }

    @Synchronized
    fun writeVerifiedBytesAtomic(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        ref: UiThemeFileRef,
        rawBytes: ByteArray
    ): Boolean {
        if (!verifyRawBytes(rawBytes, ref)) return false
        val dir = channelDir(gatewayIdentity, trustRootFingerprint, channel)
        if (!dir.exists() && !dir.mkdirs()) return false
        val target = fileFor(gatewayIdentity, trustRootFingerprint, channel, ref.sha256) ?: return false
        val tmp = File(dir, "${ref.sha256}.${UUID.randomUUID().toString().take(8)}.tmp")
        return try {
            FileOutputStream(tmp).use { out ->
                out.write(rawBytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!replaceFileAtomic(tmp, target)) {
                tmp.delete()
                return false
            }
            pruneOldFiles(
                dir,
                keepSha = ref.sha256,
                extraKeepSha = readLastGoodRef(gatewayIdentity, trustRootFingerprint, channel)?.sha256
            )
            true
        } catch (_: IOException) {
            tmp.delete()
            false
        }
    }

    @Synchronized
    fun readEtag(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        sha256: String
    ): String {
        val normalized = sha256.trim().lowercase(Locale.ROOT)
        if (!SHA256_REGEX.matches(normalized)) return ""
        return kv.getString(etagKey(gatewayIdentity, trustRootFingerprint, channel, normalized), "")
    }

    @Synchronized
    fun saveEtag(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        sha256: String,
        etag: String
    ) {
        val normalized = sha256.trim().lowercase(Locale.ROOT)
        if (!SHA256_REGEX.matches(normalized) || etag.isBlank()) return
        kv.putString(etagKey(gatewayIdentity, trustRootFingerprint, channel, normalized), etag.trim())
    }

    @Synchronized
    fun readLastGoodRef(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel
    ): UiThemeFileRef? {
        val raw = kv.getString(lastGoodKey(gatewayIdentity, trustRootFingerprint, channel), "")
        if (raw.isBlank()) return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        return UiThemeFileRef.fromJson(json)
    }

    @Synchronized
    fun saveLastGoodRef(
        gatewayIdentity: String,
        trustRootFingerprint: String,
        channel: ReleaseChannel,
        ref: UiThemeFileRef?
    ) {
        val key = lastGoodKey(gatewayIdentity, trustRootFingerprint, channel)
        if (ref == null) {
            kv.putString(key, "")
        } else if (ref.isSupported) {
            kv.putString(key, ref.toJson().toString())
        }
    }

    private fun replaceFileAtomic(tmp: File, target: File): Boolean {
        if (tmp.renameTo(target)) return true
        val backup = File(target.parentFile, "${target.name}.bak")
        if (backup.exists()) backup.delete()
        val movedOld = target.exists() && target.renameTo(backup)
        if (tmp.renameTo(target)) {
            if (movedOld) backup.delete()
            return true
        }
        if (movedOld) backup.renameTo(target)
        return false
    }

    private fun pruneOldFiles(dir: File, keepSha: String, extraKeepSha: String?) {
        val jsonFiles = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        if (jsonFiles.size <= maxFilesPerChannel) return
        val protectedNames = buildSet {
            add("${keepSha.lowercase(Locale.ROOT)}.json")
            if (!extraKeepSha.isNullOrBlank()) add("${extraKeepSha.lowercase(Locale.ROOT)}.json")
        }
        val candidates = jsonFiles
            .filterNot { it.name.lowercase(Locale.ROOT) in protectedNames }
            .sortedBy { it.lastModified() }
        var toDelete = jsonFiles.size - maxFilesPerChannel
        for (file in candidates) {
            if (toDelete <= 0) break
            if (file.delete()) toDelete--
        }
    }

    companion object {
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

        fun verifyRawBytes(rawBytes: ByteArray, ref: UiThemeFileRef): Boolean {
            if (!ref.isSupported) return false
            if (rawBytes.size != ref.bytes) return false
            if (rawBytes.size !in 1..UiThemeFileRef.MAX_BYTES) return false
            return UiConfigStore.sha256Hex(rawBytes) == ref.sha256
        }
    }
}
