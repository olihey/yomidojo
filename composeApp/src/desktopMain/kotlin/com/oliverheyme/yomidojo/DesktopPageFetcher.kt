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
import com.oliverheyme.yomidojo.core.reader.CbzArchiveCache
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
 * instead of BitmapFactory/BitmapRegionDecoder. PDF pages aren't supported on desktop yet.
 */
class DesktopPageFetcher(
    private val page: MangaPage,
    private val source: MangaSource,
    private val options: Options,
    private val archives: CbzArchiveCache,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val locator = page.model.substringAfter(':')
        if (page.model.startsWith("pdf:")) error("PDF pages aren't supported in the desktop app yet")
        val bytes = pageBytes(locator)
        if (page.sliceCount > 1) return sliceAt(bytes)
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
    private suspend fun sliceAt(bytes: ByteArray): FetchResult = withContext(ioDispatcher) {
        val image = Image.makeFromEncoded(bytes)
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

    class Factory(private val source: MangaSource) : Fetcher.Factory<MangaPage> {
        private val archives = CbzArchiveCache()
        override fun create(data: MangaPage, options: Options, imageLoader: ImageLoader): Fetcher =
            DesktopPageFetcher(data, source, options, archives)
    }
}

internal fun String.isImageName(): Boolean =
    substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
