package top.dzhz.plugin.pkxdt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

internal class LibraryPdf(private val context: Context) {
    private val cache = File(context.cacheDir, "plugin-pkxdt-pdf")
    private val displayWidthDp get() = (context.resources.configuration.screenWidthDp - 32).coerceAtLeast(200)

    data class Preview(val url: String, val heightDp: Int, val page: Int, val count: Int)

    fun render(file: PkxdtApi.File, page: Int): Preview {
        if (file.size > MAX_PREVIEW_BYTES) throw IOException("文件较大，请下载后打开")
        if (!cache.isDirectory && !cache.mkdirs()) throw IOException("无法创建预览缓存")
        val source = File(cache, "${file.id}-${file.updatedAt.hashCode()}.pdf")
        if (!source.isFile) {
            val partial = File.createTempFile("source-", ".tmp", cache)
            try {
                partial.outputStream().use { LibraryTransfer.copy(file, it, preview = true) }
                if (!partial.renameTo(source)) throw IOException("无法保存预览缓存")
                cache.listFiles().orEmpty().filter { it.extension == "pdf" && it != source }.forEach { it.delete() }
            } finally {
                partial.delete()
            }
        }

        val descriptor = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (e: Exception) {
            descriptor.close()
            source.delete()
            throw e
        }
        return renderer.use { document ->
            if (page !in 0 until document.pageCount) throw IOException("PDF 没有可显示的页面")
            document.openPage(page).use { sheet ->
                val width = 960
                val desiredRatio = sheet.height.toDouble() / sheet.width.coerceAtLeast(1)
                val heightDp = (displayWidthDp * desiredRatio).roundToInt().coerceIn(140, 1600)
                val height = (width * (heightDp.toDouble() / displayWidthDp)).roundToInt().coerceAtLeast(1)
                val scale = minOf(width.toFloat() / sheet.width, height.toFloat() / sheet.height)
                val transform = Matrix().apply {
                    setScale(scale, scale)
                    postTranslate((width - sheet.width * scale) / 2, (height - sheet.height * scale) / 2)
                }
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val image = File.createTempFile("page-", ".jpg", cache)
                try {
                    bitmap.eraseColor(Color.WHITE)
                    sheet.render(bitmap, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    image.outputStream().use {
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) throw IOException("无法生成预览页")
                    }
                } catch (e: Exception) {
                    image.delete()
                    throw e
                } finally {
                    bitmap.recycle()
                }
                cache.listFiles().orEmpty().filter { it.extension == "jpg" && it != image }
                    .sortedByDescending { it.lastModified() }.drop(7).forEach { it.delete() }
                Preview(Uri.fromFile(image).toString(), heightDp, page, document.pageCount)
            }
        }
    }

    companion object {
        const val MAX_PREVIEW_BYTES = 96L * 1024 * 1024
    }
}
