package top.dzhz.plugin.pkxdt

import com.xjtu.toolbox.plugin.api.Plugin
import com.xjtu.toolbox.plugin.api.PluginContext
import com.xjtu.toolbox.plugin.api.PluginEntry
import com.xjtu.toolbox.plugin.api.PluginPage
import com.xjtu.toolbox.plugin.api.PluginTool

class PkxdtPlugin : PluginEntry {
    override fun create(context: PluginContext): Plugin = object : Plugin {
        private val page = LibraryPage(context)

        override fun pages(): List<PluginPage> = listOf(page)
        override fun tools(): List<PluginTool> = emptyList()
    }
}
