package com.oliverheyme.yomidojo.core.reader

import com.oliverheyme.yomidojo.core.source.MangaSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps a couple of [CbzArchive]s open across page fetches (one `Factory` per [MangaSource],
 * long-lived for the app's lifetime — PLAN.md §6.2), so turning pages within a chapter doesn't
 * pay a fresh central-directory parse — and for SMB, a fresh file handle open/close — on every
 * single page. [maxOpen] of 2 covers "reading forward in the current chapter" plus a prefetch
 * that's already crossed into the next one.
 *
 * All access is serialized through one [Mutex] rather than per-archive: this is a
 * latency-bound workload already (network round-trips dominate any lock contention), and
 * smbj's thread-safety for concurrent reads on one shared file handle isn't something this
 * app relies on — safer to queue than to risk it, especially now that the pager prefetches
 * the next page (`ReaderScreen`'s `beyondViewportPageCount`), which is exactly the scenario
 * that would otherwise race two reads against the same handle.
 */
class CbzArchiveCache(private val maxOpen: Int = 2) {
    private val mutex = Mutex()
    private val open = LinkedHashMap<String, CbzArchive>() // iteration order = LRU

    suspend fun readPage(locator: String, fileSize: Long?, source: MangaSource, index: Int): ByteArray =
        mutex.withLock {
            val archive = open.remove(locator) ?: CbzArchive.open(locator, source, fileSize)
            open[locator] = archive // re-insert: now most-recently-used
            while (open.size > maxOpen) {
                val oldest = open.entries.iterator()
                val (oldestKey, oldestArchive) = oldest.next()
                oldest.remove()
                oldestArchive.close()
            }
            archive.readPage(index)
        }
}
