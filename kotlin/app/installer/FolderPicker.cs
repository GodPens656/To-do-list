using System;
using System.IO;
using System.Runtime.InteropServices;

// Windows Shell IFileOpenDialog. Only the vtable up to GetResult is needed.
internal static class FolderPicker
{
    [ComImport, Guid("DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7")]
    private class FileOpenDialog { }

    [ComImport, Guid("D57C7288-D4AD-4768-BE02-9D969532D960"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IFileOpenDialog
    {
        [PreserveSig] int Show(IntPtr owner);
        void SetFileTypes();
        void SetFileTypeIndex();
        void GetFileTypeIndex();
        void Advise();
        void Unadvise();
        void SetOptions(uint flags);
        void GetOptions(out uint flags);
        void SetDefaultFolder();
        void SetFolder(IShellItem item);
        void GetFolder();
        void GetCurrentSelection();
        void SetFileName();
        void GetFileName();
        void SetTitle([MarshalAs(UnmanagedType.LPWStr)] string title);
        void SetOkButtonLabel();
        void SetFileNameLabel();
        void GetResult(out IShellItem item);
    }

    [ComImport, Guid("43826D1E-E718-42EE-BC55-A1E261C37BFE"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IShellItem
    {
        void BindToHandler();
        void GetParent();
        void GetDisplayName(uint format, [MarshalAs(UnmanagedType.LPWStr)] out string path);
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode, ExactSpelling = true, PreserveSig = false)]
    private static extern void SHCreateItemFromParsingName(string path, IntPtr context, ref Guid iid, out IShellItem item);

    public static string Choose(IntPtr owner, string title, string current)
    {
        const uint PickFolders = 0x20, ForceFileSystem = 0x40, NoChangeDir = 8, FileSystemPath = 0x80058000;
        var dialog = (IFileOpenDialog)new FileOpenDialog();
        IShellItem start = null, result = null;
        try
        {
            uint flags;
            dialog.GetOptions(out flags);
            dialog.SetOptions(flags | PickFolders | ForceFileSystem | NoChangeDir);
            dialog.SetTitle(title);
            string folder = current;
            while (!String.IsNullOrEmpty(folder) && !Directory.Exists(folder))
                folder = Path.GetDirectoryName(folder);
            if (!String.IsNullOrEmpty(folder))
            {
                Guid iid = typeof(IShellItem).GUID;
                SHCreateItemFromParsingName(folder, IntPtr.Zero, ref iid, out start);
                dialog.SetFolder(start);
            }
            int status = dialog.Show(owner);
            if (status == unchecked((int)0x800704C7)) return current;
            Marshal.ThrowExceptionForHR(status);
            dialog.GetResult(out result);
            string selected;
            result.GetDisplayName(FileSystemPath, out selected);
            return selected;
        }
        finally
        {
            if (result != null) Marshal.ReleaseComObject(result);
            if (start != null) Marshal.ReleaseComObject(start);
            Marshal.ReleaseComObject(dialog);
        }
    }
}
