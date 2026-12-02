package com.lumi.agentpocket

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.EnumMap

/**
 * Outcome of classifying a decoded QR payload against the pairing URI contract
 * (accepts both `agentpocket://pair?...` and `pocketcove://pair?...`).
 */
internal sealed class PairingQrScanOutcome {
    data class Valid(
        val payload: AgentPocketPairingPayload,
        val rawUri: String
    ) : PairingQrScanOutcome()

    data class Invalid(
        val rawText: String,
        val reasonCode: PairingErrorCode = PairingErrorCode.BAD_SCHEME
    ) : PairingQrScanOutcome()
}

private val QR_DECODE_HINTS: Map<DecodeHintType, Any> = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
    put(DecodeHintType.TRY_HARDER, true)
    put(DecodeHintType.CHARACTER_SET, "UTF-8")
    put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
    put(DecodeHintType.ALSO_INVERTED, true)
}

/**
 * Pure Apache-2.0 ZXing QR decoder over a camera Y-plane (luminance) buffer.
 *
 * Strips row-stride padding cleanly (`rowStride > width`), tries [HybridBinarizer] first,
 * and falls back to [GlobalHistogramBinarizer] for high-glare LCD/OLED monitor screens.
 */
internal fun decodeQrFromLuminance(
    yBytes: ByteArray,
    width: Int,
    height: Int,
    rowStride: Int
): String? {
    if (width <= 0 || height <= 0 || rowStride < width) return null
    val minRequiredBytes = (height - 1).toLong() * rowStride.toLong() + width.toLong()
    if (minRequiredBytes <= 0L || yBytes.size.toLong() < minRequiredBytes) return null

    val packed = if (rowStride == width && yBytes.size == width * height) {
        yBytes
    } else {
        ByteArray(width * height).also { dst ->
            for (row in 0 until height) {
                System.arraycopy(yBytes, row * rowStride, dst, row * width, width)
            }
        }
    }

    val source = PlanarYUVLuminanceSource(
        packed,
        width,
        height,
        0,
        0,
        width,
        height,
        false
    )

    val reader = QRCodeReader()
    try {
        // 1. Standard HybridBinarizer (best for uneven lighting / shadows)
        try {
            val hybrid = reader.decode(BinaryBitmap(HybridBinarizer(source)), QR_DECODE_HINTS)
            if (!hybrid.text.isNullOrEmpty()) return hybrid.text
        } catch (_: ReaderException) {
            // Fall through
        } finally {
            reader.reset()
        }

        // 2. GlobalHistogramBinarizer (better for high-glare LCD/OLED monitor screens)
        try {
            val global = reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source)), QR_DECODE_HINTS)
            if (!global.text.isNullOrEmpty()) return global.text
        } catch (_: ReaderException) {
            // Fall through
        } finally {
            reader.reset()
        }

        // 3. Inverted luminance (handles light-on-dark terminal QR codes without array copy)
        try {
            val inverted = reader.decode(BinaryBitmap(HybridBinarizer(source.invert())), QR_DECODE_HINTS)
            if (!inverted.text.isNullOrEmpty()) return inverted.text
        } catch (_: ReaderException) {
            return null
        } finally {
            reader.reset()
        }
    } catch (_: Exception) {
        return null
    }
    return null
}

/**
 * Classifies a decoded QR string via [parseAgentPocketPairingUri] (supporting both
 * `agentpocket://pair` and `pocketcove://pair`).
 */
internal fun classifyScannedPairingQr(rawText: String): PairingQrScanOutcome {
    val trimmed = rawText.trim()
    return when (val parsed = parseAgentPocketPairingUri(trimmed)) {
        is PairingParseResult.Valid -> PairingQrScanOutcome.Valid(
            payload = parsed.payload,
            rawUri = trimmed
        )
        is PairingParseResult.Invalid -> PairingQrScanOutcome.Invalid(
            rawText = trimmed,
            reasonCode = parsed.reasonCode
        )
    }
}
