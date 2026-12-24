package top.dzhz.plugin.pkxdt

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest

/** Each instance is used on one descriptor callback thread. Complete blocks survive reopening the PDF. */
internal class PdfRangeSource(
    private val cache: File,
    revision: String,
    private var length: Long,
    private val renewTicket: () -> URI,
    private val fetch: (URI, Long, Long) -> PdfRange = ::requestPdfRange,
    private val cancelled: () -> Boolean = { false },
) {
    private val key = MessageDigest.getInstance("SHA-256").digest(revision.toByteArray())
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    private var ticket: URI? = null
    private var writes = 0

    init {
        trimCache()
    }

    fun size(): Long {
        if (length <= 0) block(0)
        return length
    }

    fun read(offset: Long, count: Int, output: ByteArray): Int {
        require(offset >= 0 && count in 0..output.size)
        if (count == 0 || offset >= size()) return 0
        val wanted = minOf(count.toLong(), length - offset).toInt()
        var copied = 0
        while (copied < wanted) {
            val position = offset + copied
            val payload = block(position / BLOCK_SIZE * BLOCK_SIZE)
            val from = (position % BLOCK_SIZE).toInt()
            val n = minOf(wanted - copied, payload.size - from)
            payload.copyInto(output, copied, from, from + n)
            copied += n
        }
        return copied
    }

    private fun url(): URI = ticket ?: renewTicket().also { ticket = it }

    private fun block(start: Long): ByteArray {
        if (cancelled()) throw IOException("已取消")
        val target = File(cache, "$key-$start.range")
        val expected = if (length > 0) minOf(BLOCK_SIZE, length - start) else 0
        if (expected > 0 && target.length() == expected) {
            runCatching { target.readBytes() }.getOrNull()?.takeIf { it.size.toLong() == expected }?.let {
                target.setLastModified(System.currentTimeMillis())
                return it
            }
        }
        val end = start + (if (expected > 0) expected else BLOCK_SIZE) - 1
        val block = try {
            fetch(url(), start, end)
        } catch (_: ExpiredPreviewTicket) {
            ticket = null
            if (cancelled()) throw IOException("已取消")
            fetch(url(), start, end)
        }
        if (length > 0 && block.total != length) throw IOException("文件已更新，请刷新资料列表后重试")
        length = block.total
        // A cache failure (for example, the system cleared it) should not abort a valid preview.
        runCatching {
            val partial = File.createTempFile("chunk-", ".tmp", cache)
            try {
                partial.writeBytes(block.bytes)
                partial.renameTo(target)
            } finally {
                partial.delete()
            }
        }
        if (++writes % 64 == 0) trimCache()
        return block.bytes
    }

    private fun trimCache() {
        var used = 0L
        cache.listFiles().orEmpty().filter { it.extension == "range" }
            .sortedByDescending { it.lastModified() }.forEach { file ->
                used += file.length()
                if (used > MAX_CACHE_BYTES) file.delete()
            }
    }

    companion object {
        internal const val BLOCK_SIZE = 64L * 1024
        private const val MAX_CACHE_BYTES = 64L * 1024 * 1024
    }
}

internal class ExpiredPreviewTicket : IOException("预览链接已过期，请重试")
internal data class PdfRange(val total: Long, val bytes: ByteArray)

private fun requestPdfRange(url: URI, start: Long, end: Long): PdfRange =
    PkxdtHttp.request(url, range = "bytes=$start-$end") { connection ->
        val encoding = connection.contentEncoding
        if (connection.responseCode == 206 && encoding != null && !encoding.equals("identity", ignoreCase = true)) {
            throw IOException("资料源返回了无法预览的压缩片段")
        }
        readPdfRange(connection.responseCode, connection.getHeaderField("Content-Range"), start, end) {
            connection.inputStream
        }
    }

private val contentRange = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)

internal fun readPdfRange(
    status: Int,
    header: String?,
    start: Long,
    end: Long,
    body: () -> InputStream,
): PdfRange {
    if (status in setOf(401, 403, 404, 410)) throw ExpiredPreviewTicket()
    if (status == 200) throw IOException("资料源不支持分块预览，请下载后打开")
    if (status != 206) throw IOException("读取 PDF 片段失败（HTTP $status）")
    val match = header?.let(contentRange::matchEntire)
        ?: throw IOException("资料源返回了无效的 PDF 片段")
    val total = match.groupValues[3].toLongOrNull() ?: 0
    val last = minOf(end, total - 1)
    if (total <= start || match.groupValues[1].toLongOrNull() != start ||
        match.groupValues[2].toLongOrNull() != last || last - start !in 0 until PdfRangeSource.BLOCK_SIZE
    ) throw IOException("资料源返回了无效的 PDF 片段")
    val count = (last - start + 1).toInt()
    val bytes = body().use { input ->
        val data = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(data, offset, count - offset)
            if (read <= 0) throw IOException("PDF 片段未完整接收，请重试")
            offset += read
        }
        if (input.read() != -1) throw IOException("资料源返回了无效的 PDF 片段")
        data
    }
    if (start == 0L && !bytes.copyOf(minOf(bytes.size, 1024)).toString(Charsets.ISO_8859_1).contains("%PDF-")) {
        throw IOException("资料库返回的内容不是 PDF")
    }
    return PdfRange(total, bytes)
}
