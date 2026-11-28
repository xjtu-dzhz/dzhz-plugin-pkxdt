package top.dzhz.plugin.pkxdt

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import android.util.AtomicFile
import com.xjtu.toolbox.plugin.api.PluginContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale

internal class LibraryDownloads(context: PluginContext) {
    private val resolver = context.applicationContext.contentResolver
    private val history = AtomicFile(File(context.dataDir(), "downloads.json"))

    data class Saved(val id: String, val name: String, val mime: String, val uri: Uri)

    fun recent(): List<Saved> = runCatching {
        val records = JSONArray(history.readFully().toString(Charsets.UTF_8))
        (0 until records.length()).mapNotNull { index ->
            val item = records.optJSONObject(index) ?: return@mapNotNull null
            val uri = Uri.parse(item.getString("uri"))
            if (uri.scheme != "content" || uri.authority != "media") return@mapNotNull null
            Saved(item.getString("id"), item.getString("name"), item.getString("mime"), uri)
        }
    }.getOrDefault(emptyList())

    fun exists(record: Saved): Boolean = runCatching {
        resolver.openAssetFileDescriptor(record.uri, "r")?.use { true } ?: false
    }.getOrDefault(false)

    fun save(file: PkxdtApi.File): Saved {
        val originalName = file.name.map { char ->
            if (char in charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|') || char.isISOControl()) '_' else char
        }.joinToString("").trim(' ', '.').ifBlank { "资料" }
        val prefix = "【$SOURCE_NAME】"
        val name = if (originalName.startsWith(prefix)) originalName else prefix + originalName
        val mime = file.mime.ifBlank { "application/octet-stream" }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, DIRECTORY)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("无法在下载目录创建文件")
        val saved = try {
            resolver.openOutputStream(uri, "w")?.use { output ->
                LibraryTransfer.copy(file, output)
            } ?: throw IOException("无法写入下载文件")

            val actualName = resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
            val published = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            if (resolver.update(uri, published, null, null) != 1) throw IOException("无法发布下载文件")
            Saved(file.id, actualName, mime, uri)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        runCatching { remember(saved) }
        return saved
    }

    private fun remember(saved: Saved) {
        val records = (listOf(saved) + recent().filterNot { it.id == saved.id }).take(80)
        val json = JSONArray()
        for (record in records) {
            json.put(JSONObject()
                .put("id", record.id)
                .put("name", record.name)
                .put("mime", record.mime)
                .put("uri", record.uri.toString()))
        }
        val output = history.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            history.finishWrite(output)
        } catch (e: Exception) {
            history.failWrite(output)
            throw e
        }
    }

    companion object {
        const val SOURCE_NAME = "彭康学导团"
        const val DIRECTORY = "Download/XJTUToolBox"
    }
}

internal object LibraryTransfer {
    fun copy(file: PkxdtApi.File, output: OutputStream, preview: Boolean = false): Long {
        var target = URI.create(if (preview) file.previewUrl else file.downloadUrl)
        repeat(6) {
            if (Thread.currentThread().isInterrupted) throw IOException("已取消")
            if (target.scheme != "https" || target.host == null || target.userInfo != null) {
                throw IOException("资料库返回了无效的文件链接")
            }
            val connection = target.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12_000
                connection.readTimeout = 30_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                val status = connection.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val next = connection.getHeaderField("Location")
                        ?: throw IOException("资料库返回了无效的文件链接")
                    target = target.resolve(next)
                } else {
                    if (status != 200) throw IOException("资料库未能提供文件（HTTP $status）")
                    val contentType = connection.contentType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
                    val expectedMime = file.mime.substringBefore(';').trim().lowercase(Locale.ROOT)
                    if (contentType == "text/html" && expectedMime != "text/html") {
                        throw IOException("资料库返回了网页，文件未保存")
                    }
                    val headerLength = connection.contentLengthLong
                    if (preview && headerLength > LibraryPdf.MAX_PREVIEW_BYTES) throw IOException("文件较大，请下载后打开")
                    return connection.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        val head = ByteArray(1024)
                        var headSize = 0
                        while (headSize < head.size) {
                            val read = input.read(head, headSize, head.size - headSize)
                            if (read < 0) break
                            headSize += read
                        }
                        val isPdf = preview || file.isPdf
                        if (isPdf && !String(head, 0, headSize, Charsets.ISO_8859_1).contains("%PDF-")) {
                            throw IOException("资料库返回的内容不是 PDF")
                        }
                        output.write(head, 0, headSize)
                        var bytes = headSize.toLong()
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw IOException("已取消")
                            val read = input.read(buffer)
                            if (read < 0) break
                            bytes += read
                            if (preview && bytes > LibraryPdf.MAX_PREVIEW_BYTES) throw IOException("文件较大，请下载后打开")
                            output.write(buffer, 0, read)
                        }
                        val expectedLength = headerLength.takeIf { it >= 0 } ?: file.size
                        if (bytes <= 0 || (expectedLength > 0 && bytes != expectedLength)) {
                            throw IOException("文件未完整接收，请重试")
                        }
                        bytes
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("文件链接跳转次数过多")
    }
}
