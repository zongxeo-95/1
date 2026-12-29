package com.droidforge.ide.util

import android.app.Activity
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/**
 * Handles Android 15 (targetSdk 35) edge-to-edge system bars and soft keyboard (IME) insets
 * so toolbars never sit under the status bar, content never hides behind the navigation bar,
 * and input boxes stay above the keyboard when typing.
 */
object InsetsHelper {

    fun applySystemBarsAndIme(
        activity: Activity,
        rootView: View,
        applyTop: Boolean = true,
        applyBottom: Boolean = true,
        includeIme: Boolean = true
    ) {
        val initialLeft = rootView.paddingLeft
        val initialTop = rootView.paddingTop
        val initialRight = rootView.paddingRight
        val initialBottom = rootView.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, windowInsets ->
            val systemBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = if (includeIme) {
                windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            } else {
                androidx.core.graphics.Insets.NONE
            }
            val bottomInset = if (applyBottom) maxOf(systemBars.bottom, ime.bottom) else 0
            view.updatePadding(
                left = initialLeft + systemBars.left,
                top = if (applyTop) initialTop + systemBars.top else initialTop,
                right = initialRight + systemBars.right,
                bottom = initialBottom + bottomInset
            )
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootView)
    }
}
