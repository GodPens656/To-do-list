package ru.diary.compose

import com.sun.jna.Native
import com.sun.jna.Structure
import com.sun.jna.platform.win32.Guid.GUID
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HICON
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import java.awt.Window
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal class WindowsReminderNotifications(window: Window) {
    private val shell = Native.load("shell32", NotificationShell::class.java, W32APIOptions.UNICODE_OPTIONS)
    private val data = NotificationIconData().apply {
        cbSize = size()
        hWnd = HWND(Native.getWindowPointer(window))
        uID = 1
        "Дневник".copyToWindowsBuffer(szTip)
    }
    private val icon = loadIcon()

    fun show(title: String, body: String): Boolean {
        title.copyToWindowsBuffer(data.szInfoTitle)
        body.copyToWindowsBuffer(data.szInfo)
        data.hBalloonIcon = icon
        data.dwInfoFlags = NIIF_USER or NIIF_LARGE_ICON
        data.uFlags = NIF_INFO
        if (shell.Shell_NotifyIcon(NIM_MODIFY, data)) return true

        // Register on first use and after Explorer has restarted.
        data.hIcon = icon
        data.uFlags = NIF_ICON or NIF_TIP
        if (!shell.Shell_NotifyIcon(NIM_ADD, data)) return false
        data.uFlags = NIF_INFO
        return shell.Shell_NotifyIcon(NIM_MODIFY, data)
    }

    fun close() {
        data.uFlags = 0
        shell.Shell_NotifyIcon(NIM_DELETE, data)
        User32.INSTANCE.DestroyIcon(icon)
    }

    private fun loadIcon(): HICON {
        val file = Files.createTempFile("diary-reminder-", ".ico")
        try {
            checkNotNull(javaClass.getResourceAsStream("/dnevnik.ico")).use {
                Files.copy(it, file, StandardCopyOption.REPLACE_EXISTING)
            }
            val user32 = User32.INSTANCE
            val handle = user32.LoadImage(null, file.toString(), IMAGE_ICON,
                user32.GetSystemMetrics(SM_CXICON), user32.GetSystemMetrics(SM_CYICON), LR_LOADFROMFILE)
            return HICON(checkNotNull(handle?.pointer) { "Не удалось загрузить иконку Дневника" })
        } finally {
            Files.deleteIfExists(file)
        }
    }

    private fun String.copyToWindowsBuffer(buffer: CharArray) {
        buffer.fill('\u0000')
        var end = minOf(length, buffer.lastIndex)
        if (end > 0 && this[end - 1].isHighSurrogate()) end--
        toCharArray(buffer, endIndex = end)
    }

    private companion object {
        const val NIM_ADD = 0
        const val NIM_MODIFY = 1
        const val NIM_DELETE = 2
        const val NIF_ICON = 0x02
        const val NIF_TIP = 0x04
        const val NIF_INFO = 0x10
        const val NIIF_USER = 0x04
        const val NIIF_LARGE_ICON = 0x20
        const val IMAGE_ICON = 1
        const val SM_CXICON = 11
        const val SM_CYICON = 12
        const val LR_LOADFROMFILE = 0x10
    }
}

internal interface NotificationShell : StdCallLibrary {
    fun Shell_NotifyIcon(message: Int, data: NotificationIconData): Boolean
}

// Layout of Win32 NOTIFYICONDATAW, including the notification's separate icon handle.
@Structure.FieldOrder("cbSize", "hWnd", "uID", "uFlags", "uCallbackMessage", "hIcon", "szTip",
    "dwState", "dwStateMask", "szInfo", "uTimeout", "szInfoTitle", "dwInfoFlags", "guidItem", "hBalloonIcon")
internal class NotificationIconData : Structure() {
    @JvmField var cbSize = 0
    @JvmField var hWnd: HWND? = null
    @JvmField var uID = 0
    @JvmField var uFlags = 0
    @JvmField var uCallbackMessage = 0
    @JvmField var hIcon: HICON? = null
    @JvmField var szTip = CharArray(128)
    @JvmField var dwState = 0
    @JvmField var dwStateMask = 0
    @JvmField var szInfo = CharArray(256)
    @JvmField var uTimeout = 0
    @JvmField var szInfoTitle = CharArray(64)
    @JvmField var dwInfoFlags = 0
    @JvmField var guidItem = GUID()
    @JvmField var hBalloonIcon: HICON? = null
}
