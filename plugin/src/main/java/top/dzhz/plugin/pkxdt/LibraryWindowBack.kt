package top.dzhz.plugin.pkxdt

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.inspector.WindowInspector

/** Connects the plugin's nested screens to the host's legacy Android back-key dispatch. */
internal class LibraryWindowBack(private val packageName: String) {
    private var binding: Binding? = null

    fun update(onBack: (() -> Boolean)?) {
        val current = binding
        if (onBack == null) {
            detach()
            return
        }
        if (current != null && current.window.callback === current && current.window.decorView.isAttachedToWindow) {
            current.onBack = onBack
            return
        }
        detach()

        val window = hostWindow(requireFocus = true) ?: return
        val previous = window.callback ?: return
        val replacement = Binding(window, previous, onBack)
        window.callback = replacement
        binding = replacement
    }

    fun hostWindow(requireFocus: Boolean = false): Window? =
        WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { root ->
            if (!root.isAttachedToWindow || (requireFocus && !root.hasWindowFocus())) return@firstNotNullOfOrNull null
            findActivity(root)?.takeIf { it.packageName == packageName && it.window.decorView === root }?.window
        }

    private fun detach() {
        val current = binding ?: return
        binding = null
        current.onBack = null
        if (current.window.callback === current) current.window.callback = current.previous
    }

    private fun findActivity(root: View): Activity? {
        activityIn(root.context)?.let { return it }
        val content = root.findViewById<ViewGroup>(android.R.id.content) ?: return null
        for (index in 0 until content.childCount) {
            activityIn(content.getChildAt(index).context)?.let { return it }
        }
        return null
    }

    private fun activityIn(context: Context): Activity? {
        var cursor = context
        while (cursor is ContextWrapper) {
            if (cursor is Activity) return cursor
            val base = cursor.baseContext ?: return null
            if (base === cursor) return null
            cursor = base
        }
        return null
    }

    private class Binding(
        val window: Window,
        val previous: Window.Callback,
        var onBack: (() -> Boolean)?,
    ) : Window.Callback by previous {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            val handle = onBack ?: return previous.dispatchKeyEvent(event)
            if (event.keyCode != KeyEvent.KEYCODE_BACK || !window.decorView.hasWindowFocus()) {
                return previous.dispatchKeyEvent(event)
            }
            if (event.action == KeyEvent.ACTION_DOWN) return true
            if (event.action != KeyEvent.ACTION_UP) return previous.dispatchKeyEvent(event)
            if (event.isCanceled) return true
            val view = window.decorView
            if (view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true) {
                view.windowInsetsController?.hide(WindowInsets.Type.ime())
                return true
            }
            return handle() || previous.dispatchKeyEvent(event)
        }
    }
}
