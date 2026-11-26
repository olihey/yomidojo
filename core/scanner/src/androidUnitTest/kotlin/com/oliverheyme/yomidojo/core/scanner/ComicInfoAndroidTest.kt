package com.oliverheyme.yomidojo.core.scanner

import com.oliverheyme.yomidojo.core.domain.SourceCapability
import com.oliverheyme.yomidojo.core.source.ChangeEvent
import com.oliverheyme.yomidojo.core.source.ChangeSet
import com.oliverheyme.yomidojo.core.source.MangaSource
import com.oliverheyme.yomidojo.core.source.RandomAccessHandle
import com.oliverheyme.yomidojo.core.source.SourceEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.Source
import kotlin.test.Test
import kotlin.test.assertEquals

class ComicInfoAndroidTest {

    @Test
    fun `range-capable source reads comicinfo without full open`() = runTest {
        val xml = "<ComicInfo><Series>Dandadan</Series><Title>Chapter 1</Title></ComicInfo>"
        val cbzBytes = cbzWithComicInfo(xml)
        val source = object : MangaSource {
            override val id: String = "test"
            override val capabilities: Set<SourceCapability> =
                setOf(SourceCapability.RANDOM_ACCESS, SourceCapability.RANGE_READ)

            override suspend fun list(path: String): List<SourceEntry> = emptyList()

            override suspend fun open(locator: String): Source =
                error("range path should not fall back to open()")

            override suspend fun openRandomAccess(locator: String): RandomAccessHandle =
                object : RandomAccessHandle {
                    override suspend fun readAt(offset: Long, length: Int): ByteArray {
                        val start = offset.toInt()
                        val end = minOf(cbzBytes.size, start + length)
                        return cbzBytes.copyOfRange(start, end)
                    }

                    override fun close() {}
                }

            override suspend fun changesSince(token: String?): ChangeSet = ChangeSet(emptyList(), null)

            override fun watch(path: String): Flow<ChangeEvent> = emptyFlow()
        }

        assertEquals(xml, readComicInfoXml(source, "cbz", cbzBytes.size.toLong()))
    }

    /** STORED entries with the data-descriptor flag (bit 3) and zeroed local sizes — written by
     * some downloaders; `ZipInputStream` rejects them outright. */
    @Test
    fun `range-capable source reads comicinfo from stored entries with data descriptor`() = runTest {
        val xml = "<ComicInfo><Series>Stored</Series></ComicInfo>"
        val cbzBytes = storedCbzWithDataDescriptors(listOf("001.webp" to byteArrayOf(9, 8, 7), "ComicInfo.xml" to xml.toByteArray()))
        assertEquals(xml, readComicInfoXml(rangeSource(cbzBytes), "cbz", cbzBytes.size.toLong()))
    }
}

private fun rangeSource(cbzBytes: ByteArray) = object : MangaSource {
    override val id: String = "test"
    override val capabilities: Set<SourceCapability> = setOf(SourceCapability.RANDOM_ACCESS, SourceCapability.RANGE_READ)
    override suspend fun list(path: String): List<SourceEntry> = emptyList()
    override suspend fun open(locator: String): Source = error("range path should not fall back to open()")
    override suspend fun openRandomAccess(locator: String): RandomAccessHandle = object : RandomAccessHandle {
        override suspend fun readAt(offset: Long, length: Int): ByteArray =
            cbzBytes.copyOfRange(offset.toInt(), minOf(cbzBytes.size, offset.toInt() + length))
        override fun close() {}
    }
    override suspend fun changesSince(token: String?): ChangeSet = ChangeSet(emptyList(), null)
    override fun watch(path: String): Flow<ChangeEvent> = emptyFlow()
}

/** Hand-built ZIP: method 0, flag 0x0808, local CRC/sizes zero, sizes only in the data
 * descriptor and central directory (ZipOutputStream can't produce this layout). */
internal fun storedCbzWithDataDescriptors(files: List<Pair<String, ByteArray>>): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val central = java.io.ByteArrayOutputStream()
    fun java.io.ByteArrayOutputStream.u16(v: Int) { write(v and 0xFF); write((v shr 8) and 0xFF) }
    fun java.io.ByteArrayOutputStream.u32(v: Int) { u16(v and 0xFFFF); u16((v ushr 16) and 0xFFFF) }
    for ((name, data) in files) {
        val offset = out.size()
        val crc = java.util.zip.CRC32().apply { update(data) }.value.toInt()
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        out.u32(0x04034b50); out.u16(20); out.u16(0x0808); out.u16(0); out.u16(0); out.u16(0)
        out.u32(0); out.u32(0); out.u32(0); out.u16(nameBytes.size); out.u16(0)
        out.write(nameBytes); out.write(data)
        out.u32(0x08074b50); out.u32(crc); out.u32(data.size); out.u32(data.size)
        central.u32(0x02014b50); central.u16(20); central.u16(20); central.u16(0x0808); central.u16(0)
        central.u16(0); central.u16(0); central.u32(crc); central.u32(data.size); central.u32(data.size)
        central.u16(nameBytes.size); central.u16(0); central.u16(0); central.u16(0); central.u16(0)
        central.u32(0); central.u32(offset); central.write(nameBytes)
    }
    val cdOffset = out.size()
    val cd = central.toByteArray()
    out.write(cd)
    out.u32(0x06054b50); out.u16(0); out.u16(0); out.u16(files.size); out.u16(files.size)
    out.u32(cd.size); out.u32(cdOffset); out.u16(0)
    return out.toByteArray()
}

private fun cbzWithComicInfo(xml: String): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    java.util.zip.ZipOutputStream(out).use { zip ->
        zip.putNextEntry(java.util.zip.ZipEntry("ComicInfo.xml"))
        zip.write(xml.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.putNextEntry(java.util.zip.ZipEntry("001.jpg"))
        zip.write(byteArrayOf(1, 2, 3))
        zip.closeEntry()
    }
    return out.toByteArray()
}
