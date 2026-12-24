package top.dzhz.plugin.pkxdt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

internal class LibraryPdf(private val context: Context) {
    private val cache = File(context.cacheDir, "plugin-pkxdt-pdf")
    data class Preview(val url: String, val aspectRatio: Double, val page: Int, val count: Int) {
        fun heightDp(widthDp: Int): Int = (widthDp * aspectRatio).roundToInt().coerceAtLeast(1)
    }

    fun render(file: PkxdtApi.File, page: Int): Preview {
        if (!cache.isDirectory && !cache.mkdirs()) throw IOException("无法创建预览缓存")
        val revision = file.updatedAt.ifBlank { (System.currentTimeMillis() / 86_400_000).toString() }
        val owner = Thread.currentThread()
        val source = PdfRangeSource(cache, "${file.id}:$revision:${file.size}", file.size,
            renewTicket = { PkxdtApi.previewTicket(file) }, cancelled = { owner.isInterrupted })
        return PreviewDescriptor(context, source).use { preview ->
            try {
                renderPage(preview, page)
            } catch (error: Exception) {
                throw preview.readError ?: error
            }
        }
    }

    private fun renderPage(preview: PreviewDescriptor, page: Int): Preview {
        val descriptor = preview.open()
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (error: Exception) {
            descriptor.close()
            throw error
        }
        return renderer.use { document ->
            if (page !in 0 until document.pageCount) throw IOException("PDF 没有可显示的页面")
            document.openPage(page).use { sheet ->
                val width = 960
                val desiredRatio = sheet.height.toDouble() / sheet.width.coerceAtLeast(1)
                val height = (width * desiredRatio).roundToInt().coerceIn(140, 2400)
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
                    preview.readError?.let { throw it }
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
                Preview(Uri.fromFile(image).toString(), height.toDouble() / width, page, document.pageCount)
            }
        }
    }

    private class PreviewDescriptor(
        private val context: Context,
        private val source: PdfRangeSource,
    ) : ProxyFileDescriptorCallback(), Closeable {
        private val worker = HandlerThread("pkxdt-pdf-range").apply { start() }
        @Volatile var readError: Exception? = null
            private set

        fun open(): ParcelFileDescriptor {
            val storage = context.getSystemService(StorageManager::class.java)
                ?: throw IOException("系统无法打开 PDF 预览")
            return storage.openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY, this, Handler(worker.looper),
            )
        }

        override fun onGetSize(): Long = fileAccess("size", source::size)

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
            fileAccess("read") { source.read(offset, size, data) }

        private fun <T> fileAccess(operation: String, read: () -> T): T {
            if (readError != null) throw ErrnoException(operation, OsConstants.EIO)
            return try {
                read()
            } catch (error: Exception) {
                readError = error
                throw ErrnoException(operation, OsConstants.EIO)
            }
        }

        override fun onRelease() = Unit

        override fun close() {
            worker.quitSafely()
        }
    }
}
