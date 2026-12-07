package com.lumi.agentpocket

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ISS-280 / P-1QW: In-app pure open-source (CameraX + ZXing Core) QR code pairing scanner tests.
 */
class PairingQrScannerTest {

    private fun enc(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    /**
     * Generates a synthetic Y-plane luminance buffer from a real ZXing QR matrix,
     * optionally with `rowStride > width` garbage padding bytes (matching Android Camera2 HALs)
     * and optional inverted polarity (dark-mode terminal QR).
     */
    private fun renderQrLuminance(
        content: String,
        size: Int = 320,
        rowStridePadding: Int = 0,
        inverted: Boolean = false
    ): Triple<ByteArray, Int, Int> {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 4
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val width = matrix.width
        val height = matrix.height
        val rowStride = width + rowStridePadding
        val yBytes = ByteArray(height * rowStride)
        val dark: Byte = if (inverted) 245.toByte() else 12.toByte()
        val light: Byte = if (inverted) 14.toByte() else 242.toByte()
        for (y in 0 until height) {
            val rowOffset = y * rowStride
            for (x in 0 until width) {
                yBytes[rowOffset + x] = if (matrix.get(x, y)) dark else light
            }
            // Fill trailing row-stride padding with noisy non-zero bytes to prove stripping works.
            for (p in width until rowStride) {
                yBytes[rowOffset + p] = ((y * 31 + p * 17) and 0xFF).toByte()
            }
        }
        return Triple(yBytes, width, height)
    }

    @Test
    fun decodesAndClassifiesAgentPocketPairQrWithTightAndPaddedRowStride() {
        val key = "AgentPocketKey_1234567890abcd"
        val rawUri = "agentpocket://pair?v=1&lan=${enc("http://192.168.1.42:8899/")}" +
            "&key=$key&mode=lan&host=${enc("WORKSTATION-PC")}"

        for (padding in listOf(0, 16, 64)) {
            val (yBytes, width, height) = renderQrLuminance(rawUri, size = 320, rowStridePadding = padding)
            val decoded = decodeQrFromLuminance(yBytes, width, height, rowStride = width + padding)
            assertEquals("Decoded QR text mismatch (padding=$padding)", rawUri, decoded)

            val outcome = classifyScannedPairingQr(decoded!!)
            assertTrue("Expected Valid outcome, got $outcome", outcome is PairingQrScanOutcome.Valid)
            val valid = outcome as PairingQrScanOutcome.Valid
            assertEquals(rawUri, valid.rawUri)
            assertEquals("http://192.168.1.42:8899", valid.payload.lanBase)
            assertEquals(key, valid.payload.appKey)
            assertEquals("lan", valid.payload.mode)
            assertEquals("WORKSTATION-PC", valid.payload.hostLabel)
        }
    }

    @Test
    fun decodesAndClassifiesPocketCovePairQrIncludingPaddedStrideAndInvertedTerminalQr() {
        val key = "PocketCoveKey_9876543210fedcba"
        val rawUri = "pocketcove://pair?v=1&lan=${enc("http://100.64.8.12:8899")}" +
            "&pub=${enc("https://cove.example.test:18899/p-demo/")}" +
            "&key=$key&host=${enc("POCKET-COVE-HOST")}"

        assertTrue("pocketcove://pair must be recognized as pairing URI", isAgentPocketPairingUri(rawUri))

        for ((padding, inverted) in listOf(0 to false, 32 to false, 48 to true)) {
            val (yBytes, width, height) = renderQrLuminance(
                content = rawUri,
                size = 360,
                rowStridePadding = padding,
                inverted = inverted
            )
            val decoded = decodeQrFromLuminance(yBytes, width, height, rowStride = width + padding)
            assertEquals("Decoded pocketcove QR mismatch (padding=$padding, inverted=$inverted)", rawUri, decoded)

            val outcome = classifyScannedPairingQr(decoded!!)
            assertTrue("Expected Valid pocketcove outcome, got $outcome", outcome is PairingQrScanOutcome.Valid)
            val valid = outcome as PairingQrScanOutcome.Valid
            assertEquals(rawUri, valid.rawUri)
            assertEquals("http://100.64.8.12:8899", valid.payload.lanBase)
            assertEquals("https://cove.example.test:18899/p-demo", valid.payload.publicBase)
            assertEquals(key, valid.payload.appKey)
            assertEquals("auto", valid.payload.mode)
            assertEquals("POCKET-COVE-HOST", valid.payload.hostLabel)
        }
    }

    @Test
    fun classifiesUnrelatedOrInvalidQrCleanlyWithoutThrowing() {
        val unrelated = "https://example.com/not-a-pairing-link"
        val (yBytes, width, height) = renderQrLuminance(unrelated, size = 280, rowStridePadding = 24)
        val decoded = decodeQrFromLuminance(yBytes, width, height, rowStride = width + 24)
        assertEquals(unrelated, decoded)

        val outcome = classifyScannedPairingQr(decoded!!)
        assertTrue("Expected Invalid outcome for unrelated URL, got $outcome", outcome is PairingQrScanOutcome.Invalid)
        val invalid = outcome as PairingQrScanOutcome.Invalid
        assertEquals(unrelated, invalid.rawText)
        assertEquals(PairingErrorCode.BAD_SCHEME, invalid.reasonCode)

        val unsupportedVer = classifyScannedPairingQr("pocketcove://pair?v=9&lan=http://192.168.1.2:8899")
        assertTrue(unsupportedVer is PairingQrScanOutcome.Invalid)
        assertEquals(PairingErrorCode.UNSUPPORTED_VERSION, (unsupportedVer as PairingQrScanOutcome.Invalid).reasonCode)

        val empty = classifyScannedPairingQr("   ")
        assertTrue(empty is PairingQrScanOutcome.Invalid)
        assertEquals(PairingErrorCode.EMPTY, (empty as PairingQrScanOutcome.Invalid).reasonCode)
    }

    @Test
    fun handlesMalformedOrBlankLuminanceBuffersSafely() {
        assertNull(decodeQrFromLuminance(ByteArray(0), 0, 0, 0))
        assertNull(decodeQrFromLuminance(ByteArray(100), 10, 10, 8)) // rowStride < width
        assertNull(decodeQrFromLuminance(ByteArray(50), 10, 10, 10)) // truncated buffer
        assertNull(decodeQrFromLuminance(ByteArray(64 * 64) { 200.toByte() }, 64, 64, 64)) // blank white frame
    }

}
