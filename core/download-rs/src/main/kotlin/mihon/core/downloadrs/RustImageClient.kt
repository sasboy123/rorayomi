package mihon.core.downloadrs

import android.graphics.Bitmap
import logcat.LogPriority
import logcat.asLog
import logcat.logcat
import mihon.core.downloadrs.uniffi.decodeExtendedImage
import mihon.core.downloadrs.uniffi.detectExtendedImageFormat
import java.nio.ByteBuffer

/**
 * SY-specific file
 * Manages the UniFFI boundary for the pure-Rust extended raster image decoder
 * (BMP, TIFF, ICO, TGA, QOI, PNM, Farbfeld, HDR).
 */
object RustImageClient {

    @Volatile
    private var nativeLoaded: Boolean? = null

    fun isAvailable(): Boolean {
        nativeLoaded?.let { return it }
        val loaded = try {
            System.loadLibrary("rorayomi_download_engine")
            true
        } catch (err: UnsatisfiedLinkError) {
            logcat(LogPriority.WARN) { "Rust image decoder native library unavailable\n${err.asLog()}" }
            false
        }
        nativeLoaded = loaded
        return loaded
    }

    fun detectFormat(bytes: ByteArray): String? {
        if (!isAvailable() || bytes.isEmpty()) return null
        return runCatching { detectExtendedImageFormat(bytes) }.getOrNull()
    }

    fun decodeToBitmap(
        bytes: ByteArray,
        formatHint: String? = null,
        maxWidth: Int = 4096,
        maxHeight: Int = 8192,
    ): Bitmap? {
        if (!isAvailable() || bytes.isEmpty()) return null
        return runCatching {
            val decoded = decodeExtendedImage(
                bytes = bytes,
                formatHint = formatHint,
                maxWidth = maxWidth.coerceAtLeast(1).toUInt(),
                maxHeight = maxHeight.coerceAtLeast(1).toUInt(),
            )
            val width = decoded.width.toInt()
            val height = decoded.height.toInt()
            if (width <= 0 || height <= 0) return@runCatching null
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(decoded.rgbaBytes))
            bitmap
        }.getOrElse { err ->
            logcat(LogPriority.WARN) { "Rust image decode failed ($formatHint)\n${err.asLog()}" }
            null
        }
    }
}
