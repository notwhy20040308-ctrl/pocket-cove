package com.lumi.agentpocket

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import org.json.JSONObject

internal data class DeviceDraft(
    val text: String,
    val name: String = "",
    val mime: String = "",
    val digest: String = "",
    val size: Int = 0,
) {
    fun encode() = JSONObject().put("text", text).put("name", name).put("mime", mime)
        .put("digest", digest).put("size", size)

    companion object {
        fun decode(row: JSONObject) = DeviceDraft(
            row.getString("text"), row.getString("name"), row.getString("mime"),
            row.getString("digest"), row.getInt("size"),
        )
    }
}

internal class DeviceFileSpool(filesDir: File) {
    private val folder = File(filesDir, "device-send")
    private fun item(operationId: String) = File(folder, operationId)

    fun keep(operationId: String, text: String, name: String, mime: String, snapshot: DeviceSnapshot): DeviceDraft {
        folder.mkdirs()
        val path = item(operationId)
        val buffer = ByteArray(64 * 1024)
        snapshot.file.seek(0)
        path.outputStream().use { output ->
            while (true) {
                val read = snapshot.file.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
            }
            output.fd.sync()
        }
        return DeviceDraft(text, name, mime, snapshot.digest, snapshot.length)
    }

    fun <T> open(entry: DeviceDelivery, block: (DeviceSnapshot) -> T): T {
        val draft = requireNotNull(entry.draft)
        return RandomAccessFile(item(entry.operationId), "r").use { file ->
            if (file.length() != draft.size.toLong()) throw InvalidDeviceFile()
            val sha = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = file.read(buffer)
                if (read < 0) break
                sha.update(buffer, 0, read)
            }
            val actual = sha.digest().joinToString("") { "%02x".format(it) }
            if (actual != draft.digest) throw UnverifiedDeviceFile()
            file.seek(0)
            block(DeviceSnapshot(file, draft.size, actual))
        }
    }

    fun discard(operationId: String) {
        item(operationId).delete()
    }
}
