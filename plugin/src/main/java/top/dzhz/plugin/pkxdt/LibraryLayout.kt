package top.dzhz.plugin.pkxdt

internal data class LibraryLayout(val wide: Boolean, val paneWidthDp: Int) {
    companion object {
        const val PANE_GAP_DP = 16
        private const val HOST_HORIZONTAL_PADDING_DP = 32

        fun fromWindow(widthDp: Int, heightDp: Int, smallestDp: Int): LibraryLayout {
            // 与仲英学辅使用相同的窗口断点，横屏小手机仍使用单栏。
            val wide = smallestDp >= 600 &&
                (widthDp >= 840 || (widthDp >= 600 && heightDp > 0 && heightDp < widthDp * 1.2))
            val contentWidth = (widthDp - HOST_HORIZONTAL_PADDING_DP).coerceAtLeast(200)
            val paneWidth = if (wide) (contentWidth - PANE_GAP_DP) / 2 else contentWidth
            return LibraryLayout(wide, paneWidth)
        }
    }
}
