package top.dzhz.plugin.pkxdt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.Locale

internal class LibraryBadges(context: Context) {
    private val cache = File(context.cacheDir, "plugin-pkxdt-badges")

    data class Badge(val label: String, val color: Int)

    fun load(listing: PkxdtApi.Listing): Map<Badge, String> {
        val badges = (listing.folders.map { folder(it.name) } + listing.files.map { file(it.extension) }).toSet()
        return badges.mapNotNull { badge ->
            runCatching { badge to png(badge) }.getOrNull()
        }.toMap()
    }

    private fun png(badge: Badge): String {
        if (!cache.isDirectory && !cache.mkdirs()) throw IOException("Cannot create badge cache")
        val key = badge.label.codePoints().toArray().joinToString("-")
        val target = File(cache, "$key-${badge.color.toUInt()}.png")
        if (!target.isFile) {
            val partial = File.createTempFile("badge-", ".tmp", cache)
            val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                paint.color = (badge.color and 0xFFFFFF) or 0x26000000
                canvas.drawRoundRect(1f, 1f, 119f, 119f, 32f, 32f, paint)
                paint.color = badge.color
                paint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                paint.textSize = if (badge.label.length <= 1) 56f else 34f
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText(badge.label, 60f, 60f - (paint.ascent() + paint.descent()) / 2f, paint)
                partial.outputStream().use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("Cannot encode badge")
                }
                if (!partial.renameTo(target) && !target.isFile) throw IOException("Cannot save badge")
            } finally {
                bitmap.recycle()
                partial.delete()
            }
        }
        return Uri.fromFile(target).toString()
    }

    companion object {
        private val folderColors = intArrayOf(
            0xFF3B82F6.toInt(), 0xFF14B8A6.toInt(), 0xFFF0A23C.toInt(), 0xFF8B5CF6.toInt(),
            0xFFEC4899.toInt(), 0xFF3FBF7F.toInt(), 0xFFE5484D.toInt(), 0xFF0EA5E9.toInt(),
        )

        fun folder(name: String): Badge {
            val title = name.trim().trimStart('(', '（', '[', '【', '《', '「').trimStart()
            val initial = if (title.isBlank()) "?" else title.substring(0, Character.charCount(title.codePointAt(0)))
            return Badge(initial, folderColors[(name.hashCode() and Int.MAX_VALUE) % folderColors.size])
        }

        fun file(extension: String): Badge = when (extension.uppercase(Locale.ROOT)) {
            "PDF" -> Badge("PDF", 0xFFE5484D.toInt())
            "DOC", "DOCX", "WPS", "RTF", "DOT", "DOTX", "WPT" -> Badge("DOC", 0xFF3B82F6.toInt())
            "PPT", "PPTX", "PPS", "PPSX", "POTX", "DPT", "DPS" -> Badge("PPT", 0xFFF0A23C.toInt())
            "XLS", "XLSX", "XLT", "XLTX", "ET", "CSV" -> Badge("XLS", 0xFF3FBF7F.toInt())
            "ZIP", "RAR", "7Z", "TAR", "GZ", "TGZ", "BZ2" -> Badge("ZIP", 0xFF9BA1A6.toInt())
            "TXT", "MD" -> Badge("TXT", 0xFF6B7280.toInt())
            else -> Badge(extension.take(3).ifBlank { "?" }, 0xFF8B5CF6.toInt())
        }
    }
}
