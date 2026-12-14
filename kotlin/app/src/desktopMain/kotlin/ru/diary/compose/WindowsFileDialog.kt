package ru.diary.compose

import com.sun.jna.Pointer
import com.sun.jna.StringArray
import com.sun.jna.WString
import com.sun.jna.platform.win32.COM.COMUtils.checkRC
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid.GUID
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.WTypes.CLSCTX_INPROC_SERVER
import com.sun.jna.platform.win32.WinNT.HRESULT
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.io.File

internal object WindowsFileDialog {
    private val openDialog = GUID("{DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7}")
    private val saveDialog = GUID("{C0B4E2F3-BA21-4773-8DBA-335EC946EB8B}")
    private val fileOpenInterface = GUID("{D57C7288-D4AD-4768-BE02-9D969532D960}")
    private val fileSaveInterface = GUID("{84BCCD23-5FDE-4CDB-AEA4-AF64B83D78AB}")
    private const val FOS_FORCEFILESYSTEM = 0x40
    private const val FOS_ALLOWMULTISELECT = 0x200
    private const val FOS_NOCHANGEDIR = 0x8
    private const val SIGDN_FILESYSPATH = 0x80058000.toInt()
    private const val CANCELLED = 0x800704C7.toInt()

    // Keep creation, the modal message loop and all releases on the same STA thread.
    fun select(owner: Pointer, title: String, mime: String, name: String?, multiple: Boolean): List<File> {
        require(name == null || !multiple)
        val ole = Ole32.INSTANCE
        checkRC(ole.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED or Ole32.COINIT_DISABLE_OLE1DDE))
        try {
            val result = PointerByReference()
            val clsid = if (name == null) openDialog else saveDialog
            val iid = if (name == null) fileOpenInterface else fileSaveInterface
            checkRC(ole.CoCreateInstance(clsid, null, CLSCTX_INPROC_SERVER, iid, result))
            return ComObject(result.value).use { dialog ->
                val options = IntByReference()
                dialog.call(10, options) // IFileDialog::GetOptions
                val flags = options.value or FOS_FORCEFILESYSTEM or FOS_NOCHANGEDIR
                dialog.call(9, if (multiple) flags or FOS_ALLOWMULTISELECT else flags) // SetOptions
                dialog.call(17, WString(title)) // SetTitle
                dialog.setFilters(mime)
                if (name != null) {
                    dialog.call(15, WString(name)) // SetFileName
                    if (mime == "application/zip") dialog.call(22, WString("zip")) // SetDefaultExtension
                }
                val status = dialog.invoke(3, owner) // IModalWindow::Show
                if (status == CANCELLED) return emptyList()
                checkRC(HRESULT(status))
                if (multiple) dialog.selectedFiles()
                else listOf(dialog.result(20).use { it.file() }) // IFileDialog::GetResult
            }
        } finally {
            ole.CoUninitialize()
        }
    }

    private fun ComObject.setFilters(mime: String) {
        val all = arrayOf("Все файлы (*.*)", "*.*")
        val filters = when (mime) {
            "application/zip" -> arrayOf("ZIP-архивы (*.zip)", "*.zip") + all
            "application/json" -> arrayOf("Файлы JSON (*.json)", "*.json") + all
            else -> all
        }
        // Each COMDLG_FILTERSPEC is a pair of UTF-16 string pointers.
        StringArray(filters, true).use { call(4, filters.size / 2, it) } // SetFileTypes
    }

    private fun ComObject.selectedFiles(): List<File> = result(27).use { items -> // IFileOpenDialog::GetResults
        val count = IntByReference()
        items.call(7, count) // IShellItemArray::GetCount
        List(count.value) { index ->
            items.result(8, index).use { it.file() } // IShellItemArray::GetItemAt
        }
    }

    private fun ComObject.file(): File {
        val path = PointerByReference()
        call(5, SIGDN_FILESYSPATH, path) // IShellItem::GetDisplayName
        return try {
            File(path.value.getWideString(0))
        } finally {
            Ole32.INSTANCE.CoTaskMemFree(path.value)
        }
    }

    // JNA 5.14 exposes IUnknown but lacks the Shell dialog interfaces in ShObjIdl_core.h.
    private class ComObject(pointer: Pointer) : Unknown(pointer), AutoCloseable {
        fun invoke(slot: Int, vararg args: Any): Int = _invokeNativeInt(slot, arrayOf(pointer, *args))

        fun call(slot: Int, vararg args: Any) = checkRC(HRESULT(invoke(slot, *args)))

        fun result(slot: Int, vararg args: Any): ComObject {
            val output = PointerByReference()
            call(slot, *args, output)
            return ComObject(output.value)
        }

        override fun close() { Release() }
    }
}
