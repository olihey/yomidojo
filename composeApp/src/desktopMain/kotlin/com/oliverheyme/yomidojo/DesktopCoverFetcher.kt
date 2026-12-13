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
import com.oliverheyme.yomidojo.core.source.MangaSource
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.buffer
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Desktop counterpart of the Android CoverFetcher (PLAN.md §9, §12a), same cover models and the
 * same series-cover persistence. PDF covers aren't supported on desktop yet.
 */
class DesktopCoverFetcher(
    private val data: String,
    private val seriesId: String?,
    private val source: MangaSource,
    private val repository: LibraryRepository,
    private val coversDir: String,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val locator = data.substringAfter(':')
        val bytes: ByteArray? = when {
            data.startsWith("cbz:") -> firstCbzImage(locator)
            data.startsWith("imgdir:") -> firstFolderImage(locator)
            data.startsWith("pdf:") -> error("PDF covers aren't supported in the desktop app yet")
            else -> null
        }
        val bufferedSource = if (bytes != null) {
            if (seriesId != null) {
                repository.cacheSeriesCoverIfMissing(seriesId, writeImageBytes(coversDir, "$seriesId.jpg", bytes))
            }
            Buffer().apply { write(bytes) }
        } else {
            FileSystem.SYSTEM.source(File(data).toOkioPath()).buffer()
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

    private suspend fun firstCbzImage(cbzLocator: String): ByteArray = withContext(ioDispatcher) {
        ZipInputStream(source.open(cbzLocator).buffer().inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.isImageName()) return@withContext zis.readBytes()
                entry = zis.nextEntry
            }
        }
        error("no image entry in $cbzLocator")
    }

    class Factory(
        private val source: MangaSource,
        private val repository: LibraryRepository,
        private val coversDir: String,
    ) : Fetcher.Factory<MangaCover> {
        override fun create(data: MangaCover, options: Options, imageLoader: ImageLoader): Fetcher =
            DesktopCoverFetcher(data.model, data.seriesId, source, repository, coversDir)
    }
}
