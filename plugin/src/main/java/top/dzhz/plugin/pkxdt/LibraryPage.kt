package top.dzhz.plugin.pkxdt

import android.animation.ValueAnimator
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.xjtu.toolbox.plugin.api.PluginContext
import com.xjtu.toolbox.plugin.api.PluginPage
import com.xjtu.toolbox.plugin.api.UiAlign
import com.xjtu.toolbox.plugin.api.UiButtonNode
import com.xjtu.toolbox.plugin.api.UiButtonStyle
import com.xjtu.toolbox.plugin.api.UiCardNode
import com.xjtu.toolbox.plugin.api.UiColumnNode
import com.xjtu.toolbox.plugin.api.UiDividerNode
import com.xjtu.toolbox.plugin.api.UiEmptyNode
import com.xjtu.toolbox.plugin.api.UiFieldNode
import com.xjtu.toolbox.plugin.api.UiGridNode
import com.xjtu.toolbox.plugin.api.UiIconButtonNode
import com.xjtu.toolbox.plugin.api.UiIconNode
import com.xjtu.toolbox.plugin.api.UiImageNode
import com.xjtu.toolbox.plugin.api.UiLoadingNode
import com.xjtu.toolbox.plugin.api.UiNode
import com.xjtu.toolbox.plugin.api.UiRowNode
import com.xjtu.toolbox.plugin.api.UiScrollRowNode
import com.xjtu.toolbox.plugin.api.UiSpacerNode
import com.xjtu.toolbox.plugin.api.UiTextColor
import com.xjtu.toolbox.plugin.api.UiTextNode
import com.xjtu.toolbox.plugin.api.UiTextStyle
import com.xjtu.toolbox.plugin.api.UiWeightNode
import java.io.IOException
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal class LibraryPage(private val context: PluginContext) : PluginPage() {
    private val main = Handler(Looper.getMainLooper())
    private val catalogWorker = worker()
    private val previewWorker = worker()
    private val downloadWorker = worker()
    private val downloads = LibraryDownloads(context)
    private val pdf = LibraryPdf(context.applicationContext)
    private val badges = LibraryBadges(context.applicationContext)

    private val windowBack = LibraryWindowBack(context.applicationContext.packageName)
    private var pageResumed = false
    private var windowView: View? = null
    private var layout = LibraryLayout.fromWindow(0, 0, 0)
    private val windowLayoutListener = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        updateLayout(view)
    }
    private var folderPath = emptyList<PkxdtApi.Crumb>()
    private val folderId get() = folderPath.lastOrNull()?.id
    private var sort = PkxdtApi.Sort.Default
    private var descending = false
    private var transition: ValueAnimator? = null
    private var enterOffset = 0
    private var queryInput = ""
    private var searchQuery = ""
    private var page = 1
    private var listing: PkxdtApi.Listing? = null
    private var badgeImages = emptyMap<LibraryBadges.Badge, String>()
    private var listView = false
    private var catalogError: String? = null
    private var catalogRequest: Future<*>? = null
    private var catalogGeneration = 0
    private val runSearch = Runnable { submitSearch() }

    private var selected: PkxdtApi.File? = null
    private var previewIndex = 0
    private var preview: LibraryPdf.Preview? = null
    private var previewError: String? = null
    private var previewRequest: Future<*>? = null
    private var previewGeneration = 0

    private var showDownloads = false
    private var loadedHistory = false
    private val saved = linkedMapOf<String, LibraryDownloads.Saved>()
    private val activeDownloads = mutableSetOf<String>()
    private val failedDownloads = mutableMapOf<String, String>()

    override fun id() = "library"

    override fun onStart() {
        if (queryInput.trim() != searchQuery) submitSearch()
        else if (listing == null && catalogRequest == null && catalogError == null) loadCatalog()
        if (selected?.isPdf == true && preview == null && previewError == null && previewRequest == null) {
            loadPreview(previewIndex)
        }
        if (!loadedHistory) {
            loadedHistory = true
            downloadWorker.execute {
                val history = downloads.recent()
                main.post {
                    history.asReversed().forEach { saved.putIfAbsent(it.id, it) }
                    invalidate()
                }
            }
        }
    }

    override fun onResume() {
        pageResumed = true
        val view = windowBack.hostWindow(requireFocus = true)?.decorView ?: windowBack.hostWindow()?.decorView
        windowView = view
        view?.addOnLayoutChangeListener(windowLayoutListener)
        updateLayout(view)
        updateBackBinding()
    }

    override fun onPause() {
        pageResumed = false
        windowView?.removeOnLayoutChangeListener(windowLayoutListener)
        windowView = null
        windowBack.update(null)
    }

    private fun updateLayout(view: View?) {
        val resources = view?.resources ?: context.applicationContext.resources
        val configuration = resources.configuration
        val density = resources.displayMetrics.density
        val width = view?.width?.takeIf { it > 0 }?.let { (it / density).roundToInt() }
            ?: configuration.screenWidthDp
        val height = view?.height?.takeIf { it > 0 }?.let { (it / density).roundToInt() }
            ?: configuration.screenHeightDp
        val updated = LibraryLayout.fromWindow(width, height, configuration.smallestScreenWidthDp)
        if (updated == layout) return
        if (layout.wide && !updated.wide) clearPreview()
        layout = updated
        invalidate()
        updateBackBinding()
    }

    override fun onStop() {
        transition?.cancel()
        transition = null
        enterOffset = 0
        main.removeCallbacks(runSearch)
        catalogGeneration++
        catalogRequest?.cancel(true)
        catalogWorker.purge()
        catalogRequest = null
        stopPreview()
    }

    override fun render(): UiNode = when {
        showDownloads -> UiColumnNode(downloadHistory(), spacingDp = 12)
        layout.wide -> UiRowNode(
            listOf(
                UiWeightNode(1f, UiColumnNode(library(), spacingDp = 10)),
                UiWeightNode(1f, selected?.let { file ->
                    UiColumnNode(fileDetails(file, inline = true), spacingDp = 12)
                } ?: UiCardNode(UiEmptyNode("选择一个文件", "在左侧点开文件，即可查看详情或预览 PDF"))),
            ),
            spacingDp = LibraryLayout.PANE_GAP_DP,
            vertical = UiAlign.Start,
        )
        selected != null -> UiColumnNode(fileDetails(checkNotNull(selected), inline = false), spacingDp = 12)
        else -> UiColumnNode(library(), spacingDp = 10)
    }

    private fun library(): List<UiNode> = buildList {
        val data = listing
        add(UiTextNode("资料来源：彭康学导团", UiTextStyle.Caption, secondary = true))
        add(UiFieldNode("搜课件、历年卷、笔记…", queryInput, "query"))
        if (searchQuery.isEmpty()) {
            add(UiRowNode(PkxdtApi.Sort.entries.map { option ->
                val active = sort == option
                val direction = if (!active || option == PkxdtApi.Sort.Default) "" else if (descending) " ↓" else " ↑"
                UiTextNode(option.label + direction, UiTextStyle.Caption, bold = active,
                    color = if (active) UiTextColor.Primary else UiTextColor.Secondary, actionId = "sort:${option.name}")
            }, spacingDp = 18))
        }
        val navigation = buildList<UiNode> {
            val crumbs = folderPath
            if (searchQuery.isNotEmpty()) {
                val count = data?.let { " · ${it.files.size + it.folders.size} 项" }.orEmpty()
                add(UiTextNode("检索结果$count", UiTextStyle.Caption, secondary = true))
                add(link("清除", "clear"))
            } else {
                if (crumbs.size > 1) add(link("‹ 上一级", "back"))
                add(UiTextNode("全部资料", UiTextStyle.Caption, secondary = crumbs.isEmpty(),
                    actionId = if (crumbs.isEmpty()) "" else "folder:"))
                for ((index, folder) in crumbs.withIndex()) {
                    add(UiTextNode("›", UiTextStyle.Caption, secondary = true))
                    val current = index == crumbs.lastIndex
                    add(UiTextNode(folder.name, UiTextStyle.Caption, maxLines = 1, bold = current,
                        actionId = if (current) "" else "folder:${folder.id}"))
                }
            }
        }
        add(UiRowNode(listOf(
            UiWeightNode(1f, UiScrollRowNode(navigation, spacingDp = 8)),
            link("下载记录", "history"),
        ), spacingDp = 4))

        when {
            catalogError != null -> {
                add(UiEmptyNode("暂时无法加载", catalogError.orEmpty()))
                add(UiButtonNode("重试", "retry"))
            }
            data == null -> add(UiLoadingNode(if (searchQuery.isEmpty()) "正在加载资料…" else "正在搜索…"))
            data.folders.isEmpty() && data.files.isEmpty() -> add(UiEmptyNode(
                if (searchQuery.isEmpty()) "这个目录是空的" else "没有匹配的资料",
                if (searchQuery.isEmpty()) "" else "试试课程简称或文件名",
            ))
            else -> add(UiColumnNode(listOf(UiSpacerNode(enterOffset), UiColumnNode(buildList {
                if (data.folders.isNotEmpty()) {
                    val title = if (searchQuery.isEmpty()) "文件夹" else "匹配的文件夹"
                    add(section(title, data.folders.size, toggle = true))
                    if (listView) add(group(data.folders.map(::folderTile)))
                    else add(UiGridNode(2, data.folders.map(::folderTile)))
                }
                if (data.files.isNotEmpty()) {
                    val title = if (searchQuery.isEmpty()) "文件" else "匹配的文件"
                    add(section(title, data.files.size, toggle = data.folders.isEmpty()))
                    add(group(data.files.map(::fileRow)))
                }
                if (data.totalPages > 1) {
                    add(UiRowNode(listOf(
                        UiButtonNode("上一页", "previous", UiButtonStyle.Plain, enabled = page > 1),
                        UiTextNode("$page / ${data.totalPages}", UiTextStyle.Caption, secondary = true),
                        UiButtonNode("下一页", "next", UiButtonStyle.Plain, enabled = page < data.totalPages),
                    ), horizontal = UiAlign.Center))
                }
            }, spacingDp = 10)), spacingDp = 0))
        }
    }

    private fun link(label: String, action: String) =
        UiTextNode(label, UiTextStyle.Caption, color = UiTextColor.Primary, actionId = action)

    private fun section(title: String, count: Int, toggle: Boolean): UiNode = UiRowNode(buildList {
        add(UiTextNode(title, UiTextStyle.Caption, secondary = true, bold = true))
        add(UiTextNode(count.toString(), UiTextStyle.Caption, secondary = true))
        if (toggle) {
            add(UiWeightNode(1f, UiSpacerNode(0)))
            add(UiTextNode(if (listView) "卡片视图" else "列表视图", UiTextStyle.Caption, actionId = "toggle_layout"))
        }
    }, spacingDp = 6)

    private fun group(rows: List<UiNode>) =
        UiCardNode(UiColumnNode(rows.flatMapIndexed { index, row ->
            if (index == 0) listOf(row) else listOf(UiDividerNode(), row)
        }, spacingDp = 0), paddingDp = 0)

    private fun badgeNode(badge: LibraryBadges.Badge, size: Int): UiNode {
        val url = badgeImages[badge]
        return if (url == null) {
            UiTextNode(badge.label, UiTextStyle.Caption, argb = badge.color, bold = true, maxLines = 1)
        } else {
            UiImageNode(url, size)
        }
    }

    private fun folderTile(folder: PkxdtApi.Folder): UiNode {
        val available = if (listView) layout.paneWidthDp - 35 else (layout.paneWidthDp - 10) / 2 - 34
        val size = if (listView) 30 else 36
        val ratio = (size.toFloat() / available).coerceIn(0.03f, 0.41f)
        return UiCardNode(UiRowNode(listOf(
            UiWeightNode(ratio, badgeNode(LibraryBadges.folder(folder.name), size)),
            UiWeightNode(1f - ratio, UiTextNode(folder.name, maxLines = if (listView) 1 else 2)),
        ), spacingDp = 10), actionId = "folder:${folder.id}", paddingDp = 12)
    }

    private fun fileRow(file: PkxdtApi.File): UiNode {
        val details = listOf(file.sizeLabel, file.dateLabel, if (searchQuery.isNotEmpty()) file.path else "")
            .filter(String::isNotBlank).joinToString(" · ")
        val available = (layout.paneWidthDp - if (file.hasDownload) 48 else 32).coerceAtLeast(150)
        val badgeSize = if (listView) 30 else 40
        // 图标按钮固定 40dp 宽（40dp 触控区），比原来那个文字图标宽 4dp
        val iconSize = 40
        val badgeRatio = badgeSize.toFloat() / available
        val iconRatio = if (file.hasDownload) iconSize.toFloat() / available else 0f
        val downloadIcon = when (file.id) {
            in activeDownloads -> "time"
            in saved -> "check"
            in failedDownloads -> "refresh"
            else -> "download"
        }
        val downloadLabel = when (downloadIcon) {
            "time" -> "正在下载"
            "check" -> "打开已下载的文件"
            "refresh" -> "重试下载"
            else -> "下载原文件"
        }
        return UiCardNode(UiRowNode(buildList {
            val mark = LibraryBadges.file(file.extension)
            add(UiWeightNode(badgeRatio, if (listView) {
                UiTextNode(mark.label, UiTextStyle.Caption, argb = mark.color, bold = true, maxLines = 1)
            } else {
                badgeNode(mark, badgeSize)
            }))
            val compact = listView && searchQuery.isEmpty() && layout.paneWidthDp >= 286
            val infoWeight = if (compact) (106f / available).coerceAtMost(0.37f) else 0f
            add(UiWeightNode(1f - badgeRatio - iconRatio - infoWeight, UiColumnNode(buildList {
                add(UiTextNode(file.name, maxLines = if (listView) 1 else 2))
                if (!compact && details.isNotBlank()) {
                    add(UiTextNode(details, UiTextStyle.Caption, secondary = true, maxLines = 1))
                }
            }, spacingDp = 3)))
            if (compact) add(UiWeightNode(infoWeight, UiRowNode(listOf(
                UiTextNode(file.sizeLabel, UiTextStyle.Caption, argb = sizeColor(file.size), maxLines = 1),
                UiTextNode(file.dateLabel.drop(2), UiTextStyle.Caption, secondary = true, maxLines = 1),
            ), spacingDp = 5)))
            if (file.hasDownload) {
                add(UiWeightNode(iconRatio, UiRowNode(listOf(
                    if (context.appVersionCode >= 102) {
                        UiIconButtonNode(
                            name = downloadIcon,
                            actionId = "save:${file.id}",
                            enabled = file.id !in activeDownloads,
                            description = downloadLabel,
                        )
                    } else {
                        UiTextNode(
                            when (downloadIcon) {
                                "time" -> "…"
                                "check" -> "✓"
                                "refresh" -> "↻"
                                else -> "↓"
                            },
                            UiTextStyle.Title,
                            color = if (file.id in activeDownloads) UiTextColor.Secondary else UiTextColor.Primary,
                            actionId = if (file.id in activeDownloads) "" else "save:${file.id}",
                        )
                    },
                ), horizontal = UiAlign.Center)))
            }
        }, spacingDp = 11), actionId = "file:${file.id}", paddingDp = if (listView) 8 else 11)
    }

    private fun sizeColor(bytes: Long) = when {
        bytes < 1L * 1024 * 1024 -> 0xFF5FAB84.toInt()
        bytes < 5L * 1024 * 1024 -> 0xFF629AD0.toInt()
        bytes < 20L * 1024 * 1024 -> 0xFFA387D2.toInt()
        else -> 0xFFD97777.toInt()
    }

    private fun fileDetails(file: PkxdtApi.File, inline: Boolean): List<UiNode> = buildList {
        add(if (inline) link("关闭预览", "close_preview") else link("‹ 返回列表", "back"))
        add(UiCardNode(UiColumnNode(buildList {
            add(UiTextNode(file.name, UiTextStyle.Section, bold = true))
            val meta = listOf(file.extension, file.sizeLabel).filter(String::isNotBlank).joinToString(" · ")
            if (meta.isNotBlank()) add(UiTextNode(meta, UiTextStyle.Caption, secondary = true))
            val path = file.path.ifBlank { folderPath.joinToString(" / ") { it.name } }
            if (path.isNotBlank()) add(UiTextNode(path, UiTextStyle.Caption, secondary = true))
            if (!file.isPdf && file.description.isNotBlank()) add(UiTextNode(file.description))
            if (file.hasDownload) add(downloadBar(file))
        }, spacingDp = 8)))
        if (file.isPdf) {
            val image = preview
            when {
                previewError != null -> {
                    add(UiEmptyNode("无法预览 PDF", previewError.orEmpty()))
                    add(UiRowNode(listOf(
                        UiButtonNode("重试预览", "preview", UiButtonStyle.Tonal),
                        UiButtonNode("原站预览", "open_file", UiButtonStyle.Plain),
                    )))
                }
                image == null -> add(UiLoadingNode("正在准备 PDF 预览…"))
                else -> {
                    add(UiRowNode(listOf(
                        UiButtonNode("上一页", "pdf_previous", UiButtonStyle.Plain, enabled = image.page > 0),
                        UiTextNode("第 ${image.page + 1} / ${image.count} 页", UiTextStyle.Caption, secondary = true),
                        UiButtonNode("下一页", "pdf_next", UiButtonStyle.Plain, enabled = image.page + 1 < image.count),
                    ), horizontal = UiAlign.Center))
                    add(UiImageNode(image.url, image.heightDp(layout.paneWidthDp)))
                }
            }
        } else {
            add(UiButtonNode("打开原站文件页", "open_file", UiButtonStyle.Plain))
        }
    }

    private fun downloadBar(file: PkxdtApi.File): UiNode {
        val record = saved[file.id]
        val active = file.id in activeDownloads
        val error = failedDownloads[file.id]
        val summary = when {
            active -> "正在下载原文件…"
            record != null -> "已保存至 ${LibraryDownloads.DIRECTORY}/"
            error != null -> error
            else -> LibraryDownloads.DIRECTORY
        }
        val label = when {
            active -> "下载中"
            record != null -> "打开文件"
            error != null -> "重试下载"
            else -> "下载原文件"
        }
        return UiRowNode(listOf(
            UiWeightNode(1f, UiTextNode(summary, UiTextStyle.Caption, secondary = error == null,
                color = if (error != null) UiTextColor.Error else null)),
            UiButtonNode(label, "save:${file.id}", UiButtonStyle.Tonal, enabled = !active),
        ))
    }

    private fun downloadHistory(): List<UiNode> = buildList {
        add(link("‹ 返回资料库", "back"))
        add(UiTextNode("下载记录", UiTextStyle.Title))
        add(UiTextNode("${LibraryDownloads.SOURCE_NAME} · ${LibraryDownloads.DIRECTORY}", UiTextStyle.Caption, secondary = true))
        if (saved.isEmpty()) add(UiEmptyNode("还没有已保存的文件"))
        else add(group(saved.values.toList().asReversed().map { record ->
            UiCardNode(UiRowNode(listOf(
                UiIconNode("doc", 18),
                UiWeightNode(1f, UiTextNode(record.name, maxLines = 2)),
                UiTextNode("打开", UiTextStyle.Caption, color = UiTextColor.Primary),
            )), actionId = "open_saved:${record.id}", paddingDp = 12)
        }))
    }

    override fun onAction(actionId: String, value: String?) {
        val id = actionId.substringAfter(':', "")
        when (actionId.substringBefore(':')) {
            "query" -> {
                queryInput = value.orEmpty()
                main.removeCallbacks(runSearch)
                main.postDelayed(runSearch, 500)
                invalidate()
            }
            "clear" -> {
                queryInput = ""
                submitSearch()
            }
            "history" -> {
                showDownloads = true
                invalidate()
            }
            "back" -> goBack()
            "close_preview" -> {
                clearPreview()
                invalidate()
            }
            "folder" -> chooseFolder(id)
            "sort" -> PkxdtApi.Sort.entries.firstOrNull { it.name == id }?.let(::changeSort)
            "toggle_layout" -> {
                listView = !listView
                invalidate()
            }
            "retry" -> loadCatalog()
            "previous", "next" -> {
                val nextPage = page + if (actionId == "next") 1 else -1
                if (nextPage in 1..(listing?.totalPages ?: 0)) {
                    page = nextPage
                    loadCatalog()
                }
            }
            "file" -> listing?.files?.firstOrNull { it.id == id }?.let(::openFile)

            "preview" -> loadPreview(previewIndex)
            "pdf_previous" -> preview?.takeIf { it.page > 0 }?.let { loadPreview(it.page - 1) }
            "pdf_next" -> preview?.takeIf { it.page + 1 < it.count }?.let { loadPreview(it.page + 1) }
            "open_file" -> selected?.let { launch(Intent(Intent.ACTION_VIEW, Uri.parse(it.webUrl)), "打不开原站网页") }
            "save" -> (selected?.takeIf { it.id == id } ?: listing?.files?.firstOrNull { it.id == id })
                ?.takeIf { it.hasDownload }?.let(::saveOrOpen)
            "open_saved" -> saved[id]?.let(::openSaved)
        }
        updateBackBinding()
    }

    private fun submitSearch() {
        main.removeCallbacks(runSearch)
        val query = queryInput.trim()
        if (query == searchQuery) {
            invalidate()
            return
        }
        clearPreview()
        searchQuery = query
        page = 1
        loadCatalog()
    }

    private fun chooseFolder(id: String) {
        if (id.isEmpty()) {
            openFolder(emptyList())
            return
        }
        val existing = folderPath.indexOfFirst { it.id == id }
        if (existing >= 0) {
            openFolder(folderPath.take(existing + 1))
            return
        }
        val item = listing?.folders.orEmpty().firstOrNull { it.id == id } ?: return
        val startingPath = if (searchQuery.isEmpty()) folderPath else emptyList()
        openFolder(item.path.takeIf { it.lastOrNull()?.id == id } ?: (startingPath + PkxdtApi.Crumb(id, item.name)))
    }

    private fun openFolder(path: List<PkxdtApi.Crumb>) {
        main.removeCallbacks(runSearch)
        clearPreview()
        folderPath = path
        queryInput = ""
        searchQuery = ""
        page = 1
        loadCatalog(animate = true)
    }

    private fun changeSort(option: PkxdtApi.Sort) {
        if (searchQuery.isNotEmpty()) return
        if (option == sort && option == PkxdtApi.Sort.Default) return
        descending = if (sort == option) !descending else option in listOf(PkxdtApi.Sort.Time, PkxdtApi.Sort.Size)
        sort = option
        page = 1
        loadCatalog()
    }

    private fun goBack(): Boolean {
        when {
            showDownloads -> {
                showDownloads = false
                invalidate()
            }
            selected != null && !layout.wide -> {
                clearPreview()
                animateCatalog()
            }
            queryInput.isNotEmpty() || searchQuery.isNotEmpty() -> {
                queryInput = ""
                submitSearch()
            }
            folderPath.isNotEmpty() -> openFolder(folderPath.dropLast(1))
            else -> return false
        }
        updateBackBinding()
        return true
    }

    private fun updateBackBinding() {
        val nested = showDownloads || (!layout.wide && selected != null) ||
            searchQuery.isNotEmpty() || queryInput.isNotEmpty() || folderPath.isNotEmpty()
        windowBack.update(if (pageResumed && nested) ::goBack else null)
    }

    private fun animateCatalog() {
        transition?.cancel()
        enterOffset = 0
        if (!ValueAnimator.areAnimatorsEnabled()) {
            invalidate()
            return
        }
        transition = ValueAnimator.ofInt(8, 0).apply {
            duration = 175
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                val offset = animator.animatedValue as Int
                if (offset != enterOffset) {
                    enterOffset = offset
                    invalidate()
                }
            }
            start()
        }
        invalidate()
    }

    private fun loadCatalog(animate: Boolean = false) {
        val generation = ++catalogGeneration
        val folder = folderId
        val query = searchQuery
        val targetPage = page
        val order = sort
        val reverse = descending
        catalogRequest?.cancel(true)
        catalogWorker.purge()
        listing = null
        catalogError = null
        invalidate()
        catalogRequest = catalogWorker.submit {
            val result = runCatching {
                val loaded = if (query.isEmpty()) PkxdtApi.browse(folder, targetPage, order, reverse) else PkxdtApi.search(query, targetPage)
                loaded to badges.load(loaded)
            }
            main.post {
                if (generation != catalogGeneration) return@post
                catalogRequest = null
                val loaded = result.getOrNull()
                listing = loaded?.first
                badgeImages = loaded?.second.orEmpty()
                catalogError = result.exceptionOrNull()?.let { message(it, "请检查网络后重试") }
                if (listing != null && query.isEmpty()) folderPath = listing?.breadcrumbs.orEmpty()
                if (animate && listing != null) animateCatalog() else invalidate()
                updateBackBinding()
            }
        }
    }

    private fun openFile(file: PkxdtApi.File) {
        if (!layout.wide) main.removeCallbacks(runSearch)
        clearPreview()
        selected = file
        if (file.isPdf) loadPreview(0) else invalidate()
    }

    private fun clearPreview() {
        if (selected == null) return
        stopPreview()
        selected = null
        preview = null
        previewError = null
        previewIndex = 0
    }

    private fun stopPreview() {
        previewGeneration++
        previewRequest?.cancel(true)
        previewWorker.purge()
        previewRequest = null
    }

    private fun loadPreview(page: Int) {
        val file = selected?.takeIf { it.isPdf } ?: return
        stopPreview()
        val generation = previewGeneration
        previewIndex = page
        preview = null
        previewError = null
        invalidate()
        previewRequest = previewWorker.submit {
            val result = runCatching { pdf.render(file, page) }
            main.post {
                if (generation != previewGeneration) return@post
                previewRequest = null
                preview = result.getOrNull()
                previewError = result.exceptionOrNull()?.let { message(it, "这份 PDF 暂无法渲染，可以下载后打开") }
                invalidate()
            }
        }
    }

    private fun saveOrOpen(file: PkxdtApi.File) {
        saved[file.id]?.let {
            openSaved(it)
            return
        }
        if (!activeDownloads.add(file.id)) return
        failedDownloads.remove(file.id)
        invalidate()
        downloadWorker.execute {
            val result = runCatching { downloads.save(file) }
            main.post {
                activeDownloads.remove(file.id)
                result.onSuccess { record ->
                    saved[record.id] = record
                    context.toast("已保存至 ${LibraryDownloads.DIRECTORY}/${record.name}")
                }.onFailure { error ->
                    val text = message(error, "无法保存文件，请重试")
                    failedDownloads[file.id] = text
                    context.toast(text)
                }
                invalidate()
            }
        }
    }

    private fun openSaved(record: LibraryDownloads.Saved) {
        downloadWorker.execute {
            val exists = downloads.exists(record)
            main.post {
                if (exists) {
                    launch(Intent(Intent.ACTION_VIEW).setDataAndType(record.uri, record.mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "请在系统文件管理器的 XJTUToolBox 目录打开")
                } else {
                    saved.remove(record.id)
                    invalidate()
                    context.toast("文件已移动或删除，可以重新下载")
                }
            }
        }
    }

    private fun launch(intent: Intent, failure: String) {
        runCatching { context.applicationContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { context.toast(failure) }
    }

    private fun message(error: Throwable, fallback: String): String {
        val text = (error as? IOException)?.message.orEmpty()
        return text.takeIf { it.firstOrNull()?.let { first -> first in '一'..'鿿' } == true } ?: fallback
    }

    private fun worker() = ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ).apply { allowCoreThreadTimeOut(true) }
}
