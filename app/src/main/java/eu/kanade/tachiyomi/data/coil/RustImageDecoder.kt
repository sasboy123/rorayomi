package eu.kanade.tachiyomi.data.coil

import android.graphics.Bitmap
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import eu.kanade.domain.base.BasePreferences
import mihon.core.downloadrs.RustImageClient
import okio.BufferedSource
import tachiyomi.core.common.util.system.ImageUtil
import java.io.IOException
import kotlin.math.min

/**
 * SY-specific file
 * Coil fallback decoder backed by pure-Rust `image` crate (BMP, TIFF, ICO, TGA, QOI, PNM, Farbfeld, HDR).
 * Only activates when [BasePreferences.experimentalImageViewer] is enabled.
 */
class RustImageDecoder(
    private val source: ImageSource,
    private val options: Options,
    private val formatHint: String?,
) : Decoder {

    override suspend fun decode(): DecodeResult {
        val bytes = source.source().use(BufferedSource::readByteArray)
        val maxWidth = options.size.widthPx(options.scale) { MAX_DIMENSION }.coerceIn(64, MAX_DIMENSION)
        val maxHeight = options.size.heightPx(options.scale) { MAX_DIMENSION }.coerceIn(64, MAX_DIMENSION)
        val bitmap = RustImageClient.decodeToBitmap(
            bytes = bytes,
            formatHint = formatHint,
            maxWidth = if (options.webtoonStrips) MAX_STRIP_WIDTH else maxWidth,
            maxHeight = maxHeight,
        ) ?: throw IOException("Failed to decode extended image format (${formatHint ?: "unknown"})")

        if (options.webtoonStrips) {
            val strips = sliceIntoStrips(bitmap)
            if (strips.size > 1) {
                bitmap.recycle()
            }
            return DecodeResult(
                image = ImageDecoder.StripsImage(strips),
                isSampled = false,
            )
        }

        return DecodeResult(
            image = bitmap.asImage(),
            isSampled = false,
        )
    }

    private fun sliceIntoStrips(bitmap: Bitmap): List<Bitmap> {
        val width = bitmap.width.coerceAtLeast(1)
        val rowBytes = width * 4
        val stripRows = (STRIP_BYTES / rowBytes).coerceAtLeast(1)
        if (bitmap.height <= stripRows) {
            val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            return listOf(copy ?: bitmap)
        }
        val strips = mutableListOf<Bitmap>()
        var top = 0
        while (top < bitmap.height) {
            val rows = min(stripRows, bitmap.height - top)
            val slice = Bitmap.createBitmap(bitmap, 0, top, width, rows)
            val immutable = slice.copy(Bitmap.Config.ARGB_8888, false)
            if (immutable != null && immutable !== slice) {
                slice.recycle()
                strips.add(immutable)
            } else {
                strips.add(slice)
            }
            top += rows
        }
        return strips
    }

    class Factory(
        private val basePreferences: BasePreferences,
    ) : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
            if (!basePreferences.experimentalImageViewer.get()) return null
            val peeked = result.source.source().peek().inputStream().use { stream ->
                val header = ByteArray(32)
                val read = stream.read(header)
                if (read > 0) {
                    ImageUtil.findExtendedImageType(header, read) ?: detectTgaMime(result.mimeType)
                } else {
                    detectTgaMime(result.mimeType)
                }
            }
            if (peeked == null) return null
            return RustImageDecoder(
                source = result.source,
                options = options,
                formatHint = peeked.extension,
            )
        }

        private fun detectTgaMime(mimeType: String?): ImageUtil.ImageType? {
            val lower = mimeType?.lowercase() ?: return null
            return when {
                lower.contains("tga") || lower.contains("targa") -> ImageUtil.ImageType.TGA
                else -> null
            }
        }

        override fun equals(other: Any?) = other is Factory

        override fun hashCode() = javaClass.hashCode()
    }
}

private const val MAX_DIMENSION = 4096
private const val MAX_STRIP_WIDTH = 4096
private const val STRIP_BYTES = 4 * 1024 * 1024
