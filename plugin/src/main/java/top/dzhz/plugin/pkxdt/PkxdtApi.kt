package top.dzhz.plugin.pkxdt

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.text.Collator
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal object PkxdtApi {
    const val SITE = "https://v2.pkxdt.cn"
    private const val API = "/api/v1"
    private const val PAGE_SIZE = 20
    private val validId = Regex("[0-9a-fA-F-]{36}")
    private val dayFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.of("Asia/Shanghai"))

    data class Crumb(val id: String, val name: String)

    data class Folder(
        val id: String,
        val name: String,
        val description: String,
        val fileCount: Int,
        val sizeBytes: Long,
        val updatedAt: String,
        val path: List<Crumb>,
    )

    enum class Sort(val label: String, val field: String) {
        Default("默认", ""),
        Name("名称", "name"),
        Time("时间", "updated_at"),
        Size("大小", "size_bytes"),
    }

    data class File(
        val id: String,
        val name: String,
        val description: String,
        val size: Long,
        val mime: String,
        val previewKind: String,
        val path: String,
        val hasDownload: Boolean,
        val updatedAt: String,
        val dateLabel: String,
    ) {
        val webUrl get() = "$SITE/files/$id"
        val downloadUrl get() = "$SITE$API/files/$id/download"

        val extension get() = name.substringAfterLast('.', "").uppercase(Locale.ROOT).take(8)
        val isPdf get() = previewKind == "pdf" || mime.equals("application/pdf", ignoreCase = true)

        val sizeLabel: String
            get() = when {
                size >= 1_048_576 -> String.format(Locale.ROOT, "%.1f MB", size / 1_048_576.0)
                size >= 1024 -> String.format(Locale.ROOT, "%.1f KB", size / 1024.0)
                size > 0 -> "$size B"
                else -> ""
            }
    }

    data class Listing(
        val breadcrumbs: List<Crumb> = emptyList(),
        val folders: List<Folder> = emptyList(),
        val files: List<File> = emptyList(),
        val totalPages: Int = 1,
    )

    fun browse(folderId: String?, page: Int, sort: Sort = Sort.Default, descending: Boolean = false): Listing {
        val path = if (folderId == null) "$API/folders" else "$API/folders/$folderId"
        val directory = get(path).getJSONObject("data")
        val order = if (descending) "desc" else "asc"
        val sortQuery = if (sort == Sort.Default) "" else "&sort=${sort.field}&order=$order"
        val files = if (folderId == null) null else get("$path/files?page=$page&limit=$PAGE_SIZE$sortQuery")
        val folders = sortFolders(visibleFolders(directory.getJSONArray("folders").objects().map(::folder)), sort, descending)
        return Listing(
            breadcrumbs = directory.optJSONArray("breadcrumb").objects().map(::crumb),
            folders = folders,
            files = files?.getJSONArray("data").objects().map(::file),
            totalPages = totalPages(files),
        )
    }

    fun search(query: String, page: Int): Listing {
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        val result = get("$API/search?q=$encoded&page=$page&limit=$PAGE_SIZE")
        return Listing(
            folders = if (page == 1) visibleFolders(result.optJSONArray("folders").objects().map(::folder)) else emptyList(),
            files = result.getJSONArray("data").objects().map(::file),
            totalPages = totalPages(result),
        )
    }

    private fun totalPages(result: JSONObject?) =
        (result?.optJSONObject("meta")?.optInt("total_pages", 1) ?: 1).coerceAtLeast(1)

    private fun id(item: JSONObject): String = item.getString("id").also {
        require(validId.matches(it)) { "资料标识格式无效" }
    }

    private fun crumb(item: JSONObject) = Crumb(id(item), item.getString("name"))

    private fun sortFolders(folders: List<Folder>, sort: Sort, descending: Boolean): List<Folder> {
        val comparator = when (sort) {
            Sort.Default -> return folders
            Sort.Name -> {
                val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
                compareBy<Folder, String>(collator) { it.name }
            }
            Sort.Time -> compareBy { it.updatedAt }
            Sort.Size -> compareBy { it.sizeBytes }
        }
        return folders.sortedWith(if (descending) comparator.reversed() else comparator)
    }

    private fun folder(item: JSONObject) = Folder(
        id(item),
        item.getString("name"),
        item.optString("description"),
        item.optInt("file_count", -1),
        item.optLong("size_bytes"),
        item.optString("updated_at"),
        item.optJSONArray("path").objects().map(::crumb),
    )

    private fun file(item: JSONObject) = File(
        id = id(item),
        name = item.getString("name"),
        description = item.optString("description"),
        size = item.optLong("size_bytes"),
        mime = item.optString("mime_type"),
        previewKind = item.optString("preview_kind"),
        path = item.optJSONArray("path").objects().joinToString(" / ") { it.getString("name") },
        hasDownload = item.optString("download_url") == "$API/files/${id(item)}/download",
        updatedAt = item.optString("updated_at"),
        dateLabel = runCatching { dayFormat.format(Instant.parse(item.getString("created_at"))) }.getOrDefault(""),
    )

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

    // The API count includes descendants. A missing count (-1) is still unknown.
    internal fun visibleFolders(folders: List<Folder>) = folders.filter { it.fileCount != 0 }

    fun previewTicket(file: File): URI {
        val url = get("$API/files/${file.id}/preview/ticket").getJSONObject("data").getString("url")
        return try {
            URI.create(SITE).resolve(url)
        } catch (_: IllegalArgumentException) {
            throw IOException("资料库返回了无效的预览链接")
        }
    }

    private fun get(path: String): JSONObject =
        PkxdtHttp.request(URI.create(SITE + path), accept = "application/json", followRedirects = false) { connection ->
            val status = connection.responseCode
            if (status !in 200..299) {
                throw IOException(if (status == 429) "请求过于频繁，请稍后重试" else "资料库暂不可用（HTTP $status）")
            }
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        }
}
