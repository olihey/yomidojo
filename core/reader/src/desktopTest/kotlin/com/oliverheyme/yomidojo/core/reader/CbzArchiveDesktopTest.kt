package com.oliverheyme.yomidojo.core.reader

import androidx.compose.ui.geometry.Size
import com.oliverheyme.yomidojo.core.domain.SourceCapability
import com.oliverheyme.yomidojo.core.source.ChangeSet
import com.oliverheyme.yomidojo.core.source.MangaSource
import com.oliverheyme.yomidojo.core.source.RandomAccessHandle
import com.oliverheyme.yomidojo.core.source.SourceEntry
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The shared JVM CbzArchive (PLAN.md §12a) on the desktop target, incl. the javax.xml
 * ComicInfo page-size parse that replaced android.util.Xml. */
class CbzArchiveDesktopTest {

    private fun cbz(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private class BytesSource(private val bytes: ByteArray, ranged: Boolean) : MangaSource {
        override val id = "test"
        override val capabilities =
            if (ranged) setOf(SourceCapability.RANDOM_ACCESS, SourceCapability.RANGE_READ) else emptySet()
        override suspend fun list(path: String) = emptyList<SourceEntry>()
        override suspend fun open(locator: String) = Buffer().write(bytes)
        // Short read at EOF, like a real file/SMB handle (the ranged path over-reads a little).
        override suspend fun openRandomAccess(locator: String) = object : RandomAccessHandle {
            override suspend fun readAt(offset: Long, length: Int): ByteArray =
                bytes.copyOfRange(offset.toInt(), minOf(bytes.size, (offset + length).toInt()))
            override fun close() {}
        }
        override suspend fun changesSince(token: String?) = ChangeSet(emptyList(), null)
        override fun watch(path: String) = emptyFlow<com.oliverheyme.yomidojo.core.source.ChangeEvent>()
    }

    private val comicInfo = """
        <?xml version="1.0" encoding="utf-8"?>
        <ComicInfo><Pages>
          <Page Image="0" ImageWidth="800" ImageHeight="1200" />
          <Page Image="1" ImageWidth="1600" ImageHeight="1200" />
        </Pages></ComicInfo>
    """.trimIndent().toByteArray()

    @Test
    fun readsPagesInNameOrderAndComicInfoSizes() = runBlocking {
        val bytes = cbz("002.jpg" to byteArrayOf(2), "001.jpg" to byteArrayOf(1), "ComicInfo.xml" to comicInfo)
        for (ranged in listOf(true, false)) {
            val archive = CbzArchive.open("x.cbz", BytesSource(bytes, ranged), bytes.size.toLong())
            assertEquals(2, archive.pageCount)
            assertContentEquals(byteArrayOf(1), archive.readPage(0))
            assertContentEquals(byteArrayOf(2), archive.readPage(1))
            assertEquals(Size(800f, 1200f), archive.knownPageSize(0))
            assertEquals(Size(1600f, 1200f), archive.knownPageSize(1))
            archive.close()
        }
    }

    @Test
    fun comicInfoWithDoctypeIsIgnored() = runBlocking {
        val hostile = ("<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>" +
            "<ComicInfo><Pages><Page Image=\"0\" ImageWidth=\"1\" ImageHeight=\"1\"/></Pages></ComicInfo>").toByteArray()
        val bytes = cbz("001.jpg" to byteArrayOf(1), "ComicInfo.xml" to hostile)
        val archive = CbzArchive.open("x.cbz", BytesSource(bytes, ranged = true), bytes.size.toLong())
        assertNull(archive.knownPageSize(0))
        archive.close()
    }
}
