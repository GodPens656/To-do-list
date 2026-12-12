package ru.diary.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.Window
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener

@Composable
internal fun DiaryWindowAppearance(window: Window) {
    if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) return
    val colors = LocalDiaryColors.current
    DisposableEffect(window, colors.background, colors.text, colors.dark) {
        fun applyColors() {
            if (!window.isDisplayable) return
            val hwnd = HWND(Native.getWindowPointer(window))
            val dwm = DwmApi.instance
            fun set(attribute: Int, value: Int) =
                dwm.DwmSetWindowAttribute(hwnd, attribute, IntByReference(value), Int.SIZE_BYTES)

            set(DWMWA_USE_IMMERSIVE_DARK_MODE, if (colors.dark) 1 else 0)
            set(DWMWA_CAPTION_COLOR, colors.background.toColorRef())
            set(DWMWA_TEXT_COLOR, colors.text.toColorRef())
        }
        val listener = HierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() != 0L) applyColors()
        }
        window.addHierarchyListener(listener)
        applyColors()
        onDispose { window.removeHierarchyListener(listener) }
    }
}

private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
private const val DWMWA_CAPTION_COLOR = 35
private const val DWMWA_TEXT_COLOR = 36

private fun Color.toColorRef(): Int {
    val rgb = toArgb()
    return ((rgb and 0xff) shl 16) or (rgb and 0xff00) or ((rgb ushr 16) and 0xff)
}

private interface DwmApi : StdCallLibrary {
    fun DwmSetWindowAttribute(hwnd: HWND, attribute: Int, value: IntByReference, size: Int): Int

    companion object {
        val instance: DwmApi by lazy { Native.load("dwmapi", DwmApi::class.java) }
    }
}
