package com.lumi.agentpocket

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.text.Normalizer
import java.util.zip.ZipInputStream

internal const val MAX_PACK_BYTES = 12 * 1024 * 1024
internal const val MAX_PACK_JSON_BYTES = 64 * 1024
private const val MAX_ASSET_BYTES = 1536 * 1024
private const val MAX_TOTAL_ASSET_BYTES = 8 * 1024 * 1024
private const val MAX_MEMBERS = 64
private val rootFiles = setOf("manifest.json", "tokens.json", "layouts.json", "signature.json")
internal val packRasterExtensions = setOf("png", "jpg", "jpeg", "webp")
private val assetExtensions = packRasterExtensions + setOf("wasm", "svg")

internal fun ByteArray.strictUtf8(): String = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(this)).toString()

internal fun InputStream.readPackBytes(limit: Int, path: String): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer, 0, minOf(buffer.size, limit - result.size() + 1))
        if (count < 0) return result.toByteArray()
        requirePack(count <= limit - result.size(), PackProblem.EntrySize, path)
        result.write(buffer, 0, count)
    }
}

internal fun isPackAssetPath(path: String): Boolean =
    path.startsWith("assets/") && path.length <= 240 &&
        Normalizer.isNormalized(path, Normalizer.Form.NFC) &&
        path.split('/').all { segment ->
            segment.isNotEmpty() && segment != "." && segment != ".." &&
                segment == segment.trim() && !segment.endsWith('.') &&
                segment.none { it.isISOControl() || it in "\\:<>\"|?*" }
        }

internal fun String.packExtension(): String = substringAfterLast('.', "").lowercase()

/**
 * Check the original ZIP envelope before streaming members. ZipInputStream alone stops at
 * the central directory and would otherwise also accept local records from a truncated ZIP.
 */
internal class PackArchive(private val bytes: ByteArray) {
    fun read(): Map<String, ByteArray> {
        requirePack(bytes.size in 22..MAX_PACK_BYTES, PackProblem.ArchiveSize)
        val end = endRecord()
        val count = short(end + 10)
        requirePack(short(end + 4) == 0 && short(end + 6) == 0 &&
            count in 3..MAX_MEMBERS && short(end + 8) == count, PackProblem.ArchiveDirectory)
        val central = word(end + 16)
        requirePack(central in 1 until end && word(end + 12) == end - central, PackProblem.ArchiveDirectory)

        var cursor = central
        val members = ArrayList<Member>(count)
        val names = HashSet<String>(count)
        var assetBytes = 0
        repeat(count) { index ->
            val position = (index + 1).toString()
            requirePack(cursor <= end - 46 && word(cursor) == 0x02014b50, PackProblem.ArchiveRecord, position)
            val nameSize = short(cursor + 28)
            val next = cursor + 46 + nameSize + short(cursor + 30) + short(cursor + 32)
            requirePack(nameSize in 1..960 && next <= end && short(cursor + 34) == 0,
                PackProblem.ArchiveRecord, position)
            val name = try {
                bytes.copyOfRange(cursor + 46, cursor + 46 + nameSize).strictUtf8()
            } catch (e: CharacterCodingException) {
                failPack(PackProblem.ArchiveRecord, position, cause = e)
            }
            val asset = isPackAssetPath(name)
            val extension = name.packExtension()
            requirePack(name in rootFiles || asset && extension in assetExtensions, PackProblem.UnsupportedPath, name)
            requirePack(names.add(name), PackProblem.DuplicatePath, name)
            val unixType = word(cursor + 38) ushr 28
            requirePack(short(cursor + 4) ushr 8 != 3 || unixType == 0 || unixType == 8, PackProblem.EntryType, name)
            val size = word(cursor + 24)
            val minimum = if (extension == "wasm") 0 else 1
            val maximum = if (asset) MAX_ASSET_BYTES else MAX_PACK_JSON_BYTES
            requirePack(size in minimum..maximum, PackProblem.EntrySize, name)
            if (asset) assetBytes += size
            requirePack(assetBytes <= MAX_TOTAL_ASSET_BYTES, PackProblem.ArchiveBudget)
            val flags = short(cursor + 8)
            val method = short(cursor + 10)
            // UTF-8, optional deflate settings and the ordinary ZIP data descriptor.
            requirePack(flags and 0x080e == flags && method in setOf(0, 8) &&
                (method == 8 || flags and 0x000e == 0), PackProblem.Compression, name)
            members += Member(name, flags, method, word(cursor + 16), word(cursor + 20), size, word(cursor + 42))
            cursor = next
        }
        requirePack(cursor == end, PackProblem.ArchiveDirectory)
        for (name in names) {
            var slash = name.indexOf('/')
            while (slash >= 0) {
                requirePack(name.substring(0, slash) !in names, PackProblem.FilePathConflict, name)
                slash = name.indexOf('/', slash + 1)
            }
        }

        val files = LinkedHashMap<String, ByteArray>(count)
        var local = 0
        for (member in members.sortedBy { it.offset }) {
            requirePack(member.offset == local, PackProblem.EntryIntegrity, member.name)
            val next = localEnd(member, central)
            files[member.name] = readMember(member, local, next)
            local = next
        }
        requirePack(local == central, PackProblem.ArchiveDirectory)
        return files
    }

    private fun readMember(member: Member, start: Int, end: Int): ByteArray {
        return try {
            ZipInputStream(ByteArrayInputStream(bytes, start, end - start)).use { zip ->
                val entry = zip.nextEntry ?: failPack(PackProblem.EntryIntegrity, member.name)
                requirePack(member.name == entry.name && member.method == entry.method,
                    PackProblem.EntryIntegrity, member.name)
                val data = zip.readPackBytes(member.size, member.name)
                requirePack(data.size == member.size && entry.compressedSize == member.compressed.toLong() &&
                    entry.crc == (member.crc.toLong() and 0xffffffffL), PackProblem.EntryIntegrity, member.name)
                data
            }
        } catch (e: IOException) {
            failPack(PackProblem.EntryIntegrity, member.name, cause = e)
        }
    }

    private fun localEnd(member: Member, central: Int): Int {
        val offset = member.offset
        requirePack(offset <= central - 30 && word(offset) == 0x04034b50 &&
            short(offset + 6) == member.flags && short(offset + 8) == member.method,
            PackProblem.EntryIntegrity, member.name)
        val name = member.name.toByteArray(Charsets.UTF_8)
        val start = offset + 30 + short(offset + 26) + short(offset + 28)
        requirePack(short(offset + 26) == name.size && start <= central &&
            name.indices.all { name[it] == bytes[offset + 30 + it] } &&
            member.compressed in 0..central - start, PackProblem.EntryIntegrity, member.name)
        val dataEnd = start + member.compressed
        if (member.flags and 8 == 0) {
            requirePack(word(offset + 14) == member.crc && word(offset + 18) == member.compressed &&
                word(offset + 22) == member.size, PackProblem.EntryIntegrity, member.name)
            return dataEnd
        }
        val descriptor = if (dataEnd <= central - 16 && word(dataEnd) == 0x08074b50) dataEnd + 4 else dataEnd
        requirePack(descriptor <= central - 12 && word(descriptor) == member.crc &&
            word(descriptor + 4) == member.compressed && word(descriptor + 8) == member.size,
            PackProblem.EntryIntegrity, member.name)
        return descriptor + 12
    }

    private fun endRecord(): Int {
        for (offset in bytes.size - 22 downTo maxOf(0, bytes.size - 22 - 65535)) {
            if (word(offset) == 0x06054b50 && offset + 22 + short(offset + 20) == bytes.size) return offset
        }
        failPack(PackProblem.ArchiveDirectory)
    }

    private fun short(start: Int): Int =
        (bytes[start].toInt() and 255) or ((bytes[start + 1].toInt() and 255) shl 8)

    private fun word(start: Int): Int = short(start) or (short(start + 2) shl 16)

    private data class Member(
        val name: String, val flags: Int, val method: Int, val crc: Int,
        val compressed: Int, val size: Int, val offset: Int
    )
}
