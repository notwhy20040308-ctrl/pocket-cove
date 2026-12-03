package com.lumi.agentpocket

import android.content.Context
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.time.OffsetDateTime
import java.util.Base64

object UpdateDelta {
    private const val MAX_BYTES = 200L * 1024 * 1024
    private val hash = Regex("[a-f0-9]{64}")
    private val b64 = Regex("[a-zA-Z0-9_-]+")

    data class Artifact(val path: String, val bytes: Long, val sha256: String, val baseSha256: String)
    data class Offer(val delta: Artifact?)

    private fun decode(s: String, maxLength: Int): ByteArray {
        require(s.length in 1..maxLength && b64.matches(s))
        return Base64.getUrlDecoder().decode(s)
    }

    private fun publicKey(value: String): PublicKey = KeyFactory.getInstance("EC")
        .generatePublic(X509EncodedKeySpec(decode(value.trim(), 256)))

    internal fun ecdsaAlgorithmFor(key: PublicKey): String {
        val bits = (key as? ECPublicKey)?.params?.order?.bitLength() ?: 0
        return when {
            bits >= 384 -> "SHA384withECDSA"
            bits >= 256 -> "SHA256withECDSA"
            else -> throw IllegalArgumentException("Unsupported EC key size: $bits")
        }
    }

    private fun verified(key: PublicKey, envelope: JSONObject, maxLength: Int): JSONObject {
        val data = decode(envelope.getString("payload"), maxLength)
        val signature = decode(envelope.getString("signature"), 220)
        val verifier = Signature.getInstance(ecdsaAlgorithmFor(key))
        verifier.initVerify(key)
        verifier.update(data)
        require(verifier.verify(signature))
        return JSONObject(data.toString(Charsets.UTF_8))
    }

    private fun verifiedWithAnyRoot(roots: String, envelope: JSONObject, maxLength: Int): JSONObject {
        val keys = roots.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        require(keys.isNotEmpty())
        var lastError: Throwable? = null
        for (rawKey in keys) {
            try {
                return verified(publicKey(rawKey), envelope, maxLength)
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalArgumentException("Signature verification failed")
    }

    fun offer(context: Context, json: JSONObject, release: AppUpdater.ReleaseManifest, baseVersion: Long): Offer? =
        runCatching {
            val root = context.assets.open("agent-pocket-update-root.txt").bufferedReader().use { it.readText() }
            if (root.isBlank()) return@runCatching null
            offer(root, json, release, baseVersion, System.currentTimeMillis())
        }.getOrNull()

    fun offer(root: String, json: JSONObject, release: AppUpdater.ReleaseManifest, baseVersion: Long, nowMs: Long): Offer? =
        runCatching {
            val offer = json.getJSONObject("signedUpdate")
            val grant = verifiedWithAnyRoot(root, offer.getJSONObject("grant"), 2048)
            require(grant.getInt("schema") == 1 && grant.getString("packageName") == release.packageName)
            require(grant.getString("channel") == release.channel)
            require(release.versionCode in grant.getLong("firstVersion")..grant.getLong("lastVersion"))
            require(OffsetDateTime.parse(grant.getString("expiresAt")).toInstant().toEpochMilli() > nowMs)
            val signed = verified(publicKey(grant.getString("publicKey")), offer.getJSONObject("release"), 16_384)
            require(signed.getInt("schema") == 1 && signed.getString("channel") == release.channel)
            require(signed.getString("packageName") == release.packageName && signed.getLong("versionCode") == release.versionCode)
            require(signed.getString("versionName") == release.versionName && signed.getLong("bytes") == release.bytes)
            require(signed.getString("sha256") == release.sha256 && signed.getString("signerSha256") == release.signerSha256)
            require(signed.getString("downloadPath") == release.downloadPath && signed.getString("publishedAt") == release.publishedAt)
            val deltas = signed.getJSONArray("deltas")
            require(deltas.length() <= 5)
            val candidates = (0 until deltas.length()).mapNotNull {
                val item = deltas.getJSONObject(it)
                if (item.optString("format") != "bsdiff40-v1" || item.optLong("baseVersionCode") != baseVersion) return@mapNotNull null
                val bytes = item.getLong("bytes")
                val patchHash = item.getString("sha256")
                val baseHash = item.getString("baseSha256")
                val path = item.getString("downloadPath")
                val expectedSuffix = ReleaseChannel.querySuffix(release.channel)
                if (bytes !in 1L until release.bytes || !hash.matches(patchHash) || !hash.matches(baseHash) ||
                    path != "/api/app/updates/" + release.versionCode + "/delta/" + patchHash + expectedSuffix) return@mapNotNull null
                Artifact(path, bytes, patchHash, baseHash)
            }
            Offer(candidates.minByOrNull { it.bytes })
        }.getOrNull()

    fun rebuild(base: File, patch: File, target: File, expectedSize: Long, checkActive: () -> Unit = {}) {
        require(expectedSize in 1L..MAX_BYTES && base.length() in 1L..MAX_BYTES && patch.length() in 32L..MAX_BYTES)
        val header = ByteArray(32)
        RandomAccessFile(patch, "r").use { it.readFully(header) }
        require(header.copyOfRange(0, 8).contentEquals("BSDIFF40".toByteArray(Charsets.US_ASCII)))
        val controlSize = number(header, 8)
        val diffSize = number(header, 16)
        require(number(header, 24) == expectedSize)
        val body = patch.length() - 32
        require(controlSize in 1L..body && diffSize in 1L until body - controlSize)
        section(patch, 32, controlSize).use { controlPart ->
            section(patch, 32 + controlSize, diffSize).use { diffPart ->
                section(patch, 32 + controlSize + diffSize, body - controlSize - diffSize).use { extraPart ->
                    RandomAccessFile(base, "r").use { old ->
                        FileOutputStream(target).use { out ->
                            applyDiff(old, DataInputStream(BZip2CompressorInputStream(controlPart)),
                                DataInputStream(BZip2CompressorInputStream(diffPart)),
                                DataInputStream(BZip2CompressorInputStream(extraPart)), out, expectedSize, checkActive)
                            out.fd.sync()
                        }
                    }
                }
            }
        }
    }

    private fun applyDiff(old: RandomAccessFile, control: DataInputStream, diff: DataInputStream,
                          extra: DataInputStream, out: FileOutputStream, targetBytes: Long,
                          checkActive: () -> Unit) {
        val word = ByteArray(8)
        val work = ByteArray(64 * 1024)
        val original = ByteArray(work.size)
        val oldBytes = old.length()
        var source = 0L
        var written = 0L
        var instructions = 0
        fun next(): Long {
            control.readFully(word)
            return number(word, 0)
        }
        while (written < targetBytes) {
            checkActive()
            if (++instructions > 1_000_000) throw IOException("Too many delta instructions")
            val matched = next()
            val added = next()
            val seek = next()
            require(matched in 0L..targetBytes - written)
            require(added in 0L..targetBytes - written - matched && seek in -2 * MAX_BYTES..2 * MAX_BYTES)
            require(matched != 0L || added != 0L || seek != 0L)
            var offset = 0L
            while (offset < matched) {
                checkActive()
                val n = minOf(work.size.toLong(), matched - offset).toInt()
                diff.readFully(work, 0, n)
                val position = source + offset
                val first = maxOf(0L, -position)
                val last = minOf(n.toLong(), oldBytes - position)
                if (first < last) {
                    old.seek(position + first)
                    val count = (last - first).toInt()
                    old.readFully(original, 0, count)
                    for (i in 0 until count) {
                        val byte = i + first.toInt()
                        work[byte] = (work[byte] + original[i]).toByte()
                    }
                }
                out.write(work, 0, n)
                offset += n
            }
            offset = 0L
            while (offset < added) {
                checkActive()
                val n = minOf(work.size.toLong(), added - offset).toInt()
                extra.readFully(work, 0, n)
                out.write(work, 0, n)
                offset += n
            }
            source += matched + seek
            require(source in -2 * MAX_BYTES..2 * MAX_BYTES)
            written += matched + added
        }
        require(control.read() == -1 && diff.read() == -1 && extra.read() == -1)
    }

    private fun number(bytes: ByteArray, start: Int): Long {
        var result = (bytes[start + 7].toInt() and 127).toLong()
        for (index in 6 downTo 0) result = result * 256 + (bytes[start + index].toInt() and 255)
        return if ((bytes[start + 7].toInt() and 128) == 0) result else -result
    }

    private fun section(file: File, start: Long, size: Long) = object : InputStream() {
        private val input = RandomAccessFile(file, "r").apply { seek(start) }
        private var remaining = size
        override fun read(): Int {
            if (remaining == 0L) return -1
            val value = input.read()
            if (value < 0) throw IOException("Truncated delta")
            remaining--
            return value
        }
        override fun read(data: ByteArray, offset: Int, count: Int): Int {
            if (count == 0) return 0
            if (remaining == 0L) return -1
            val length = minOf(remaining, count.toLong()).toInt()
            input.readFully(data, offset, length)
            remaining -= length
            return length
        }
        override fun close() = input.close()
    }.buffered(32 * 1024)
}
