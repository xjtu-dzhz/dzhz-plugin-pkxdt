package top.dzhz.plugin.pkxdt

import android.annotation.TargetApi
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/** Gives the active library subpage the first chance to handle Android Back. */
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

        val window = hostWindow(requireFocus = true) ?: hostWindow() ?: return
        val previous = window.callback ?: return
        val replacement = Binding(window, previous, onBack)
        window.callback = replacement
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            replacement.registerPredictiveBack()
        }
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
        current.unregisterPredictiveBack?.invoke()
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
        var unregisterPredictiveBack: (() -> Unit)? = null
            private set

        @TargetApi(Build.VERSION_CODES.TIRAMISU)
        fun registerPredictiveBack() {
            val dispatcher = window.onBackInvokedDispatcher
            val callback = OnBackInvokedCallback { handleBack() }
            // The library's subpage takes precedence over the host's plugin route.
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
            unregisterPredictiveBack = { dispatcher.unregisterOnBackInvokedCallback(callback) }
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (onBack == null || event.keyCode != KeyEvent.KEYCODE_BACK || !window.decorView.hasWindowFocus()) {
                return previous.dispatchKeyEvent(event)
            }
            if (event.action == KeyEvent.ACTION_DOWN) return true
            if (event.action != KeyEvent.ACTION_UP) return previous.dispatchKeyEvent(event)
            if (event.isCanceled) return true
            return handleBack() || previous.dispatchKeyEvent(event)
        }

        private fun handleBack(): Boolean {
            val handle = onBack ?: return false
            val view = window.decorView
            if (view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true) {
                view.windowInsetsController?.hide(WindowInsets.Type.ime())
                return true
            }
            return handle()
        }
    }
}
