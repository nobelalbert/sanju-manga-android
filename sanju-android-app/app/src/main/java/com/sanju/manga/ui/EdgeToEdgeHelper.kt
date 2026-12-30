package com.sanju.manga.ui

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/**
 * Applies Android 15+ edge-to-edge system bar insets safely while remembering each
 * view's original XML padding so repeated inset dispatches never accumulate padding.
 */
object EdgeToEdgeHelper {

    fun applyTopSystemBarInset(view: View) {
        val initialTop = view.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, windowInsets ->
            val topInset = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top
            v.updatePadding(top = initialTop + topInset)
            windowInsets
        }
        requestApplyInsetsWhenAttached(view)
    }

    fun applyBottomSystemBarInset(view: View) {
        val initialBottom = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, windowInsets ->
            val bottomInset = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            v.updatePadding(bottom = initialBottom + bottomInset)
            windowInsets
        }
        requestApplyInsetsWhenAttached(view)
    }

    fun applyTopAndBottomSystemBarInsets(view: View) {
        val initialTop = view.paddingTop
        val initialBottom = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, windowInsets ->
            val bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(
                top = initialTop + bars.top,
                bottom = initialBottom + bars.bottom
            )
            windowInsets
        }
        requestApplyInsetsWhenAttached(view)
    }

    private fun requestApplyInsetsWhenAttached(view: View) {
        if (view.isAttachedToWindow) {
            ViewCompat.requestApplyInsets(view)
        } else {
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    ViewCompat.requestApplyInsets(v)
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
    }
}
