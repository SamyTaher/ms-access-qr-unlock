package com.accessqr.unlock.qr

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/**
 * Offline ZXing QR analyzer for CameraX ImageAnalysis.
 * Works on every Android device without requiring Google Play Services.
 */
class QrAnalyzer(
    private val isPaused: () -> Boolean,
    private val onQrDecoded: (String) -> Unit
) : ImageAnalysis.Analyzer {

    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.CHARACTER_SET to "UTF-8"
            )
        )
    }

    private var lastScanTime = 0L

    override fun analyze(image: ImageProxy) {
        try {
            if (isPaused()) return
            val now = System.currentTimeMillis()
            if (now - lastScanTime < 220L) return

            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer
            val data = ByteArray(buffer.remaining())
            buffer.get(data)

            val width = image.width
            val height = image.height
            val rowStride = plane.rowStride

            // Convert strided Y plane into tightly packed luminance array if needed
            val yBytes = if (rowStride == width) {
                data
            } else {
                val packed = ByteArray(width * height)
                for (row in 0 until height) {
                    val srcOffset = row * rowStride
                    val copyLen = minOf(width, data.size - srcOffset)
                    if (copyLen > 0) {
                        System.arraycopy(data, srcOffset, packed, row * width, copyLen)
                    }
                }
                packed
            }

            val source = PlanarYUVLuminanceSource(
                yBytes,
                width,
                height,
                0,
                0,
                width,
                height,
                false
            )

            val decodedText = tryDecode(BinaryBitmap(HybridBinarizer(source)))
                ?: tryDecode(BinaryBitmap(HybridBinarizer(source.invert())))

            if (!decodedText.isNullOrBlank()) {
                lastScanTime = now
                onQrDecoded(decodedText)
            }
        } catch (_: Exception) {
            // Ignore single-frame decode errors
        } finally {
            image.close()
        }
    }

    private fun tryDecode(bitmap: BinaryBitmap): String? {
        return try {
            reader.decodeWithState(bitmap).text
        } catch (_: Exception) {
            null
        } finally {
            reader.reset()
        }
    }
}
