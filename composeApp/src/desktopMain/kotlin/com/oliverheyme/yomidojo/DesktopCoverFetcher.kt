package com.oliverheyme.yomidojo

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.oliverheyme.yomidojo.core.data.LibraryRepository
import com.oliverheyme.yomidojo.core.domain.ioDispatcher
import androidx.compose.ui.graphics.asSkiaBitmap
import com.oliverheyme.yomidojo.core.reader.CbzArchive
import com.oliverheyme.yomidojo.core.reader.PageTarget
import com.oliverheyme.yomidojo.core.reader.PdfPageProvider
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import com.oliverheyme.yomidojo.core.source.MangaSource
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.buffer
import java.io.File
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Desktop counterpart of the Android CoverFetcher (PLAN.md §9, §12a), same cover models and the
 * same series-cover persistence. PDF covers render page 0 with PDFBox and JPEG-encode it.
 */
class DesktopCoverFetcher(
    private val data: String,
    private val seriesId: String?,
    private val source: MangaSource,
    private val repository: LibraryRepository,
    private val coversDir: String,
    private val pdfCacheDir: String,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val locator = data.substringAfter(':')
        val bytes: ByteArray? = when {
            data.startsWith("cbz:") -> firstCbzImage(locator)
            data.startsWith("imgdir:") -> firstFolderImage(locator)
            data.startsWith("pdf:") -> firstPdfPageJpeg(locator)
            else -> null
        }
        val bufferedSource = if (bytes != null) {
            if (seriesId != null) {
                repository.cacheSeriesCoverIfMissing(seriesId, writeImageBytes(coversDir, "$seriesId.jpg", bytes))
            }
            Buffer().apply { write(bytes) }
        } else {
            val file = File(data)
            if (seriesId != null && file.isFile && file.length() == 0L) {
                // Same guard as Android: drop a 0-byte persisted cover so it re-extracts.
                file.delete()
                repository.clearSeriesCoverIf(seriesId, data)
                error("empty cover file $data")
            }
            FileSystem.SYSTEM.source(file.toOkioPath()).buffer()
        }
        return SourceFetchResult(
            source = ImageSource(bufferedSource, FileSystem.SYSTEM),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }

    private suspend fun firstFolderImage(dirLocator: String): ByteArray {
        val first = source.list(dirLocator)
            .filter { !it.isDirectory && it.name.isImageName() }
            .minByOrNull { it.name }
            ?: error("no images in $dirLocator")
        return withContext(ioDispatcher) { source.open(first.locator).buffer().use { it.readByteArray() } }
    }

    /** Same as the Android CoverFetcher: forward-stream to the first image, and fall back to
     * [CbzArchive]'s central-directory reader for STORED entries with a data descriptor, which
     * `ZipInputStream` returns as 0 bytes or rejects. */
    private suspend fun firstCbzImage(cbzLocator: String): ByteArray {
        val streamed = withContext(ioDispatcher) {
            try {
                ZipInputStream(source.open(cbzLocator).buffer().inputStream()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory && entry.name.isImageName()) {
                            return@withContext zis.readBytes().takeIf { it.isNotEmpty() }
                        }
                        entry = zis.nextEntry
                    }
                    null
                }
            } catch (_: ZipException) {
                null
            }
        }
        if (streamed != null) return streamed
        val archive = CbzArchive.open(cbzLocator, source, fileSize = null)
        try {
            if (archive.pageCount > 0) return archive.readPage(0)
        } finally {
            archive.close()
        }
        error("no image entry in $cbzLocator")
    }

    private suspend fun firstPdfPageJpeg(pdfLocator: String): ByteArray {
        val provider = PdfPageProvider.create(pdfLocator, source, fileSize = null, pdfCacheDir = pdfCacheDir)
        try {
            val bitmap = provider.loadPage(0, PageTarget(COVER_RENDER_W_PX, COVER_RENDER_H_PX)).asSkiaBitmap()
            return Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.JPEG, 85)?.bytes
                ?: error("could not encode PDF cover")
        } finally {
            provider.close()
        }
    }

    class Factory(
        private val source: MangaSource,
        private val repository: LibraryRepository,
        private val coversDir: String,
        private val pdfCacheDir: String,
    ) : Fetcher.Factory<MangaCover> {
        override fun create(data: MangaCover, options: Options, imageLoader: ImageLoader): Fetcher =
            DesktopCoverFetcher(data.model, data.seriesId, source, repository, coversDir, pdfCacheDir)
    }

    private companion object {
        const val COVER_RENDER_W_PX = 600
        const val COVER_RENDER_H_PX = 900
    }
}
