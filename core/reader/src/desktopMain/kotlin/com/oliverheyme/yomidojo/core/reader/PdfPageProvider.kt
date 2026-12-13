package com.oliverheyme.yomidojo.core.reader

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.oliverheyme.yomidojo.core.domain.ioDispatcher
import com.oliverheyme.yomidojo.core.source.MangaSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer

/**
 * Desktop [PageProvider] for PDF chapters (PLAN.md §12a, §16): Apache PDFBox instead of Pdfium,
 * same surface as the Android class (`create`, `loadPage`, `pageSize`, `close`) so the reader and
 * the desktop Coil fetchers treat them alike. The file is materialized locally by the shared
 * [PdfFileCache] first, exactly as on Android. PDFBox isn't thread-safe, so renders are
 * serialized per document.
 */
class PdfPageProvider private constructor(private val document: PDDocument) : PageProvider {

    private val renderer = PDFRenderer(document)
    private val lock = Mutex()

    override val pageCount: Int get() = document.numberOfPages

    override suspend fun loadPage(index: Int, target: PageTarget): ImageBitmap = lock.withLock {
        withContext(ioDispatcher) {
            val size = pointSize(index)
            // Fit into the decode target, like Android's PdfPageProvider (PLAN.md §8 memory).
            val scale = minOf(target.maxWidthPx / size.width, target.maxHeightPx / size.height)
                .coerceAtMost(PDF_MAX_RENDER_SCALE)
            renderer.renderImage(index, scale, ImageType.RGB).toComposeImageBitmap()
        }
    }

    override suspend fun pageSize(index: Int): Size = lock.withLock { pointSize(index) }

    /** Page size in points as displayed: crop box, with 90/270-degree rotation applied. */
    private fun pointSize(index: Int): Size {
        val page = document.getPage(index)
        val box = page.cropBox
        val rotated = page.rotation % 180 != 0
        return if (rotated) Size(box.height, box.width) else Size(box.width, box.height)
    }

    override fun close() = document.close()

    companion object {
        private const val PDF_MAX_RENDER_SCALE = 4f

        suspend fun create(
            pdfLocator: String,
            source: MangaSource,
            fileSize: Long?,
            pdfCacheDir: String,
            onProgress: (bytesCopied: Long, totalBytes: Long?) -> Unit = { _, _ -> },
        ): PdfPageProvider {
            val file = PdfFileCache.materialize(pdfLocator, source, fileSize, pdfCacheDir, onProgress)
            val document = withContext(ioDispatcher) { Loader.loadPDF(file) }
            return PdfPageProvider(document)
        }
    }
}
