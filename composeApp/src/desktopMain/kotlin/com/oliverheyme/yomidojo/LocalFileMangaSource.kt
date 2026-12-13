package com.oliverheyme.yomidojo

import com.oliverheyme.yomidojo.core.domain.SourceCapability
import com.oliverheyme.yomidojo.core.domain.ioDispatcher
import com.oliverheyme.yomidojo.core.source.ChangeEvent
import com.oliverheyme.yomidojo.core.source.ChangeSet
import com.oliverheyme.yomidojo.core.source.MangaSource
import com.oliverheyme.yomidojo.core.source.RandomAccessHandle
import com.oliverheyme.yomidojo.core.source.SourceEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import okio.Source
import okio.source
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Desktop counterpart of SafMangaSource (PLAN.md §6, §12a): a plain folder on disk. Locators are
 * absolute file paths. A macOS app outside the App Store isn't sandboxed, so there is no
 * permission grant to persist; [canAccess] just checks the folder is still there (an
 * unplugged external drive, say).
 */
class LocalFileMangaSource : MangaSource {

    override val id: String = "local"
    override val capabilities: Set<SourceCapability> =
        setOf(SourceCapability.RANDOM_ACCESS, SourceCapability.RANGE_READ)

    override suspend fun canAccess(rootLocator: String): Boolean = withContext(ioDispatcher) {
        File(rootLocator).let { it.isDirectory && it.canRead() }
    }

    override suspend fun list(path: String): List<SourceEntry> = withContext(ioDispatcher) {
        File(path).listFiles().orEmpty()
            .filterNot { it.isHidden }
            .map { file ->
                SourceEntry(
                    locator = file.absolutePath,
                    name = file.name,
                    isDirectory = file.isDirectory,
                    size = if (file.isDirectory) null else file.length(),
                    changeToken = file.lastModified().toString(),
                )
            }
    }

    override suspend fun open(locator: String): Source = withContext(ioDispatcher) {
        File(locator).source()
    }

    /** One FileChannel serving positional reads, like SafMangaSource's file descriptor. */
    override suspend fun openRandomAccess(locator: String): RandomAccessHandle = withContext(ioDispatcher) {
        val channel = FileChannel.open(File(locator).toPath(), StandardOpenOption.READ)
        object : RandomAccessHandle {
            override suspend fun readAt(offset: Long, length: Int): ByteArray = withContext(ioDispatcher) {
                val buffer = ByteBuffer.allocate(length)
                var totalRead = 0
                while (totalRead < length) {
                    val n = channel.read(buffer, offset + totalRead)
                    if (n <= 0) break
                    totalRead += n
                }
                if (totalRead == length) buffer.array() else buffer.array().copyOf(totalRead)
            }
            override fun close() = channel.close()
        }
    }

    override suspend fun changesSince(token: String?): ChangeSet = ChangeSet(emptyList(), null)

    override fun watch(path: String): Flow<ChangeEvent> = emptyFlow()
}
