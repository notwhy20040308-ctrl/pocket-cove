package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AttachmentDedupCacheTest {

    @Test
    fun sha256AndCacheEntryRoundTripRespectsTtlAndSizeAndMime() {
        val bytes = "same-image-payload-bytes".toByteArray(Charsets.UTF_8)
        val hex1 = AttachmentDedupCache.sha256Hex(bytes)
        val hex2 = AttachmentDedupCache.sha256Hex("same-image-payload-bytes".toByteArray(Charsets.UTF_8))
        assertEquals(64, hex1.length)
        assertEquals(hex1, hex2)

        val now = 1_760_000_000_000L
        val srvObj = JSONObject().put("id", "att-20261126-1234").put("url", "/api/attachments/att-20261126-1234")
        val encoded = AttachmentDedupCache.encode("att-20261126-1234", srvObj, bytes.size.toLong(), "image/jpeg", now)

        val hit = AttachmentDedupCache.parseValid(encoded, bytes.size.toLong(), "image/jpeg", now + 3_600_000L)
        assertNotNull(hit)
        assertEquals("att-20261126-1234", hit!!.serverId)

        // Mismatched byte length or mime or expired TTL must miss cleanly
        assertNull(AttachmentDedupCache.parseValid(encoded, bytes.size.toLong() + 1L, "image/jpeg", now + 1000L))
        assertNull(AttachmentDedupCache.parseValid(encoded, bytes.size.toLong(), "image/png", now + 1000L))
        assertNull(AttachmentDedupCache.parseValid(encoded, bytes.size.toLong(), "image/jpeg", now + AttachmentDedupCache.DEFAULT_TTL_MS + 1000L))
    }
}
