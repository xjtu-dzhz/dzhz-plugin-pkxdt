package top.dzhz.plugin.pkxdt

import java.io.IOException
import java.net.URI
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfRangeSourceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun reusesBlocksAcrossReadsAndReopenUntilTheRevisionChanges() {
        val chunk = PdfRangeSource.BLOCK_SIZE
        val data = ByteArray((3 * chunk).toInt()) { (it % 251).toByte() }
        val requests = mutableListOf<Long>()
        var tickets = 0
        fun source(revision: String) = PdfRangeSource(
            temporary.root, revision, data.size.toLong(),
            renewTicket = { tickets++; URI.create("https://example.test") },
            fetch = { _, start, end ->
                requests.add(start)
                PdfRange(data.size.toLong(), data.copyOfRange(start.toInt(), end.toInt() + 1))
            },
        )
        val output = ByteArray(8)
        val reader = source("version-1")
        assertEquals(8, reader.read(chunk - 3, output.size, output))
        assertArrayEquals(data.copyOfRange(chunk.toInt() - 3, chunk.toInt() + 5), output)
        assertEquals(8, reader.read(chunk - 3, output.size, output))
        assertEquals(8, source("version-1").read(chunk - 3, output.size, output))
        assertEquals(0, reader.read(data.size.toLong(), output.size, output))
        assertEquals(listOf(0L, chunk), requests)
        assertEquals(1, tickets)

        source("version-2").read(0, output.size, output)
        assertEquals(listOf(0L, chunk, 0L), requests)
        assertEquals(2, tickets)
    }

    @Test
    fun renewsAnExpiredTicketOnce() {
        var issued = 0
        val seen = mutableListOf<String>()
        val source = PdfRangeSource(
            temporary.root, "revision", 10,
            renewTicket = { URI.create("https://example.test/${++issued}") },
            fetch = { ticket, _, _ ->
                seen.add(ticket.path)
                if (ticket.path == "/1") throw ExpiredPreviewTicket()
                PdfRange(10, ByteArray(10))
            },
        )
        assertEquals(2, source.read(0, 2, ByteArray(2)))
        assertEquals(listOf("/1", "/2"), seen)
    }

    @Test
    fun rejectsFullBodyAndBadRangesWithoutReadingThem() {
        var opened = false
        assertThrows(IOException::class.java) {
            readPdfRange(200, null, 0, 9) { opened = true; ByteArray(10).inputStream() }
        }
        assertThrows(IOException::class.java) {
            readPdfRange(206, "bytes 1-9/10", 0, 9) { opened = true; ByteArray(9).inputStream() }
        }
        assertFalse(opened)
        assertThrows(IOException::class.java) {
            readPdfRange(206, "bytes 0-9/10", 0, 9) { ByteArray(8).inputStream() }
        }
        val header = "%PDF-1.7".toByteArray()
        val finalBlock = readPdfRange(206, "bytes 0-7/8", 0, 65535) { header.inputStream() }
        assertEquals(8L, finalBlock.total)
        assertArrayEquals(header, finalBlock.bytes)
    }

    @Test
    fun hidesOnlyFoldersThatAreKnownToBeEmpty() {
        fun folder(name: String, count: Int) = PkxdtApi.Folder("", name, "", count, 0, "", emptyList())
        val folders = listOf(folder("empty", 0), folder("descendants", 3), folder("unknown", -1))
        assertEquals(listOf("descendants", "unknown"), PkxdtApi.visibleFolders(folders).map { it.name })
    }
}
