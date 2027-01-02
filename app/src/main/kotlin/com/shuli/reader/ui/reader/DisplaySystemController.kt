package com.shuli.reader.ui.reader

import android.os.Build
import android.view.Window
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * V04 host-level system appearance owner. [apply] captures the original window state once and
 * [restore] puts back brightness, keep-screen-on, status/navigation bar visibility and bar
 * colours. It only changes the Activity's own window (never global system settings) and is
 * safe to call repeatedly; exception paths must call [restore] in a finally block.
 */
class DisplaySystemController(private val window: Window) {
    private data class Saved(
        val brightness: Float,
        val keepScreenOn: Boolean,
        val statusBarColor: Int,
        val navigationBarColor: Int,
        val systemUiVisibility: Int,
        val lightStatusBars: Boolean,
        val lightNavigationBars: Boolean,
    )

    private var saved: Saved? = null
    private var appliedAppearance: DisplayAppearance? = null

    val hasAppliedState: Boolean get() = saved != null
    val currentBrightness: Float get() = window.attributes.screenBrightness
    val keepScreenOn: Boolean
        get() = (window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0

    fun apply(appearance: DisplayAppearance) {
        if (saved == null) {
            val attrs = window.attributes
            val keepOn = (attrs.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
            val visibility = window.decorView.systemUiVisibility
            saved = Saved(
                brightness = attrs.screenBrightness,
                keepScreenOn = keepOn,
                statusBarColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) window.statusBarColor else 0,
                navigationBarColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) window.navigationBarColor else 0,
                systemUiVisibility = visibility,
                lightStatusBars = (visibility and android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) != 0,
                lightNavigationBars = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                    (visibility and android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR) != 0,
            )
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val attrs = window.attributes
        attrs.screenBrightness = appearance.brightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        attrs.flags = if (appearance.keepScreenOn) {
            attrs.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            attrs.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        window.attributes = attrs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val dark = appearance.theme.isDark
            window.statusBarColor = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            window.navigationBarColor = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        controller.isAppearanceLightStatusBars = !appearance.theme.isDark
        controller.isAppearanceLightNavigationBars = !appearance.theme.isDark
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (appearance.systemBarsVisible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        appliedAppearance = appearance
    }

    /** Restore exactly what [apply] captured; idempotent and safe when nothing was applied. */
    fun restore() {
        val original = saved ?: return
        val attrs = window.attributes
        attrs.screenBrightness = original.brightness
        attrs.flags = if (original.keepScreenOn) {
            attrs.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            attrs.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        window.attributes = attrs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.statusBarColor = original.statusBarColor
            window.navigationBarColor = original.navigationBarColor
        }
        window.decorView.systemUiVisibility = original.systemUiVisibility
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.show(WindowInsetsCompat.Type.systemBars())
        controller.isAppearanceLightStatusBars = original.lightStatusBars
        controller.isAppearanceLightNavigationBars = original.lightNavigationBars
        window.decorView.systemUiVisibility = original.systemUiVisibility
        saved = null
        appliedAppearance = null
    }
}
