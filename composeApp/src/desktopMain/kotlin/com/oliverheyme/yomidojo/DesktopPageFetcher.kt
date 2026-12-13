package com.oliverheyme.yomidojo

import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.pxOrElse
import com.oliverheyme.yomidojo.core.domain.ioDispatcher
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import com.oliverheyme.yomidojo.core.reader.CbzArchiveCache
import com.oliverheyme.yomidojo.core.reader.PageTarget
import com.oliverheyme.yomidojo.core.reader.PdfPageProvider
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.oliverheyme.yomidojo.core.reader.drawScaled
import com.oliverheyme.yomidojo.core.source.MangaSource
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
import okio.buffer
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect

/**
 * Desktop counterpart of the Android PageFetcher (PLAN.md §8, §12a): same page models, but Skia
 * instead of BitmapFactory/BitmapRegionDecoder, and PDFBox (via core:reader's desktop
 * PdfPageProvider) instead of Pdfium.
 */
class DesktopPageFetcher(
    private val page: MangaPage,
    private val source: MangaSource,
    private val options: Options,
    private val archives: CbzArchiveCache,
    private val pdfProviders: DesktopPdfProviderCache,
    private val tallImages: DecodedImageCache,
    private val pdfCacheDir: String,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val locator = page.model.substringAfter(':')
        if (page.model.startsWith("pdf:")) return pdfPageAt(locator)
        if (page.sliceCount > 1) return sliceAt(locator)
        val bytes = pageBytes(locator)
        tooTallFallback(bytes)?.let { return it }
        return SourceFetchResult(
            source = ImageSource(Buffer().apply { write(bytes) }, FileSystem.SYSTEM),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }

    /** Same rule as Android: never hand Coil a whole page taller than [MAX_UNSLICED_PAGE_PX]. */
    private suspend fun tooTallFallback(bytes: ByteArray): FetchResult? = withContext(ioDispatcher) {
        val image = Image.makeFromEncoded(bytes)
        if (image.height <= MAX_UNSLICED_PAGE_PX) return@withContext null
        var sample = 2
        while (image.height / sample > MAX_UNSLICED_PAGE_PX) sample *= 2
        val bitmap = drawScaled(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), image.width / sample, image.height / sample)
        ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    /** One horizontal band of a page too tall to decode whole (PLAN.md §8.2). */
    private suspend fun sliceAt(locator: String): FetchResult = withContext(ioDispatcher) {
        // One decode shared by all of a page's bands (the Android RegionDecoderCache's role).
        val image = tallImages.get("${page.model}#${page.index}") { Image.makeFromEncoded(pageBytes(locator)) }
        val width = image.width
        val top = (image.height.toLong() * page.slice / page.sliceCount).toInt()
        val bottom = (image.height.toLong() * (page.slice + 1) / page.sliceCount).toInt()
        val targetWidth = options.size.width.pxOrElse { width }
        var sample = 1
        while (width / (sample * 2) >= targetWidth) sample *= 2
        val src = Rect.makeLTRB(0f, top.toFloat(), width.toFloat(), bottom.toFloat())
        val bitmap = drawScaled(image, src, width / sample, (bottom - top) / sample)
        ImageFetchResult(image = bitmap.asImage(), isSampled = sample > 1, dataSource = DataSource.DISK)
    }

    private suspend fun pdfPageAt(locator: String): FetchResult {
        val target = PageTarget(
            maxWidthPx = options.size.width.pxOrElse { DEFAULT_PDF_RENDER_PX },
            maxHeightPx = options.size.height.pxOrElse { DEFAULT_PDF_RENDER_PX },
        )
        val bitmap = pdfProviders.loadPage(locator, page.size, source, pdfCacheDir, page.index, target)
        return ImageFetchResult(image = bitmap.asSkiaBitmap().asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    private suspend fun pageBytes(locator: String): ByteArray = when {
        page.model.startsWith("cbz:") -> archives.readPage(locator, page.size, source, page.index)
        page.model.startsWith("imgdir:") -> {
            val entry = source.list(locator)
                .filter { !it.isDirectory && it.name.isImageName() }
                .sortedBy { it.name }
                .getOrNull(page.index)
                ?: error("no page ${page.index} in $locator")
            withContext(ioDispatcher) { source.open(entry.locator).buffer().use { it.readByteArray() } }
        }
        else -> error("unsupported page model: ${page.model}")
    }

    class Factory(private val source: MangaSource, private val pdfCacheDir: String) : Fetcher.Factory<MangaPage> {
        private val archives = CbzArchiveCache()
        private val pdfProviders = DesktopPdfProviderCache()
        private val tallImages = DecodedImageCache()
        override fun create(data: MangaPage, options: Options, imageLoader: ImageLoader): Fetcher =
            DesktopPageFetcher(data, source, options, archives, pdfProviders, tallImages, pdfCacheDir)
    }

    private companion object {
        const val DEFAULT_PDF_RENDER_PX = 2048
    }
}

/** Keeps a couple of PDF documents open across page fetches, like Android's PdfProviderCache. */
class DesktopPdfProviderCache(private val maxOpen: Int = 2) {
    private val mutex = Mutex()
    private val open = LinkedHashMap<String, PdfPageProvider>() // iteration order = LRU

    suspend fun loadPage(
        locator: String,
        fileSize: Long?,
        source: MangaSource,
        pdfCacheDir: String,
        index: Int,
        target: PageTarget,
    ): ImageBitmap = mutex.withLock {
        val provider = open.remove(locator) ?: PdfPageProvider.create(locator, source, fileSize, pdfCacheDir)
        open[locator] = provider
        while (open.size > maxOpen) {
            val oldest = open.entries.iterator()
            val evicted = oldest.next().value
            oldest.remove()
            evicted.close()
        }
        provider.loadPage(index, target)
    }
}

/** The decoded Skia image of the last couple of sliced (very tall) pages, so a page's bands
 * share one decode instead of each decoding the whole multi-megapixel image (PLAN.md §8.2). */
class DecodedImageCache(private val maxOpen: Int = 2) {
    private val mutex = Mutex()
    private val open = LinkedHashMap<String, Image>()

    suspend fun get(key: String, decode: suspend () -> Image): Image = mutex.withLock {
        val image = open.remove(key) ?: decode()
        open[key] = image
        while (open.size > maxOpen) {
            val oldest = open.entries.iterator()
            oldest.next()
            oldest.remove()
        }
        image
    }
}

internal fun String.isImageName(): Boolean =
    substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
