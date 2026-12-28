using Microsoft.Win32;
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;

internal sealed class Installation
{
    const string Uninstall = @"HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Uninstall\{B82E7FDD-095F-4154-A153-148194B08B35}_is1";
    static readonly string Local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
    internal static readonly Version Version = Assembly.GetExecutingAssembly().GetName().Version;
    internal readonly string PreviousApp, PreviousProfile, PreviousVersion;
    internal string App, Profile;
    internal bool DesktopIcon;

    internal Installation() : this((string)Registry.GetValue(Uninstall, "InstallLocation", null),
        (string)Registry.GetValue(@"HKEY_CURRENT_USER\Software\Diary", "DataDir", null) ?? Path.Combine(Local, "Diary"),
        (string)Registry.GetValue(Uninstall, "DisplayVersion", null))
    {
        DesktopIcon = PreviousApp == null || (string)Registry.GetValue(Uninstall, "Inno Setup CodeFile: DiaryDesktopIcon", "0") == "1";
    }

    internal Installation(string previousApp, string previousProfile, string previousVersion)
    {
        PreviousApp = previousApp;
        PreviousProfile = previousProfile;
        PreviousVersion = previousVersion;
        App = (PreviousApp ?? Path.Combine(Local, "Programs", "Diary")).TrimEnd('\\');
        Profile = PreviousProfile;
    }

    internal string Launcher { get { return Path.Combine(App, "releases", Version.ToString(3), "Diary.exe"); } }

    internal static bool Inside(string path, string parent)
    {
        return (Path.GetFullPath(path).TrimEnd('\\') + "\\").StartsWith(
            Path.GetFullPath(parent).TrimEnd('\\') + "\\", StringComparison.OrdinalIgnoreCase);
    }

    internal static bool Same(string a, string b) { return Inside(a, b) && Inside(b, a); }

    static void CheckFolder(string path, bool requireEmpty)
    {
        if (!Path.IsPathRooted(path) || Same(path, Path.GetPathRoot(path)))
            throw new IOException("Выберите отдельную папку, а не корень диска.");
        if (requireEmpty && Directory.Exists(path) && Directory.EnumerateFileSystemEntries(path).Any())
            throw new IOException("Выберите пустую папку. В этой уже есть файлы:\n" + path);
        Directory.CreateDirectory(path);
        using (new FileStream(Path.Combine(path, Path.GetRandomFileName()), FileMode.CreateNew, FileAccess.Write,
                              FileShare.None, 1, FileOptions.DeleteOnClose)) { }
    }

    internal void Validate()
    {
        if (Inside(Profile, App) || Inside(App, Profile) || Inside(App, PreviousProfile) ||
            (PreviousApp != null && Inside(Profile, PreviousApp)))
            throw new IOException("Выберите отдельные папки для программы и данных. Они не должны находиться одна внутри другой.");
        if (!Same(Profile, PreviousProfile) && (Inside(Profile, PreviousProfile) || Inside(PreviousProfile, Profile)))
            throw new IOException("Выберите папку за пределами прежнего профиля.");
        if (PreviousApp != null && (Process.GetProcessesByName("Diary").Length != 0 || Process.GetProcessesByName("DiaryBackend").Length != 0))
            throw new IOException("Закройте Дневник, чтобы продолжить установку. Проверьте также область уведомлений.");
        if (PreviousVersion != null && new Version(PreviousVersion) > Version)
            throw new IOException("Уже установлена более новая версия Дневника (" + PreviousVersion + ").");
        if (PreviousApp != null && !Same(PreviousApp, App) && Directory.Exists(PreviousApp))
            throw new IOException("Для смены папки программы сначала удалите прежнюю версию. Данные пользователя сохранятся.");
        CheckFolder(App, PreviousApp == null || !Same(App, PreviousApp));
        CheckFolder(Profile, !Same(Profile, PreviousProfile));
    }

    // Only copy Diary-owned data. Never traverse junctions or merge profiles.
    static readonly string[] ProfileEntries = { ".diary-key", "secret.py", "diary-config.json", "saves", "settings", "dropbox-profile" };
    internal bool NeedsCopy
    {
        get { return !Same(Profile, PreviousProfile) && ProfileEntries.Any(name =>
            File.Exists(Path.Combine(PreviousProfile, name)) || Directory.Exists(Path.Combine(PreviousProfile, name))); }
    }

    static void CopyEntry(string source, string destination, Stack<string> created, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        var attributes = File.GetAttributes(source);
        if ((attributes & FileAttributes.ReparsePoint) != 0)
            throw new IOException("Не удалось скопировать ссылку в профиле:\n" + source);
        if ((attributes & FileAttributes.Directory) == 0)
        {
            File.Copy(source, destination, false);
            created.Push(destination);
            return;
        }
        Directory.CreateDirectory(destination);
        created.Push(destination);
        foreach (var child in Directory.EnumerateFileSystemEntries(source))
            CopyEntry(child, Path.Combine(destination, Path.GetFileName(child)), created, token);
    }

    static string Extract(string session)
    {
        Directory.CreateDirectory(session);
        string file = Path.Combine(session, "Setup.exe");
        using (var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("Engine.exe"))
        using (var output = new FileStream(file, FileMode.CreateNew, FileAccess.Write))
            stream.CopyTo(output);
        return file;
    }

    internal static int CommandLineInstall(string arguments)
    {
        string work = Path.Combine(Path.GetTempPath(), "Diary-" + Guid.NewGuid().ToString("N"));
        try
        {
            using (var engine = Process.Start(new ProcessStartInfo(Extract(work), arguments) { UseShellExecute = false }))
            {
                engine.WaitForExit();
                return engine.ExitCode;
            }
        }
        finally { Clean(work); }
    }

    static void Clean(string work)
    {
        try { Directory.Delete(work, true); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    internal async Task Run(Action<int> progress, CancellationToken token)
    {
        string work = Path.Combine(Path.GetTempPath(), "Diary-" + Guid.NewGuid().ToString("N"));
        var created = new Stack<string>();
        try
        {
            string setup = await Task.Run(() => {
                if (NeedsCopy)
                {
                    if (Directory.EnumerateFileSystemEntries(Profile).Any())
                        throw new IOException("Папка нового профиля больше не пуста. Выберите другую папку.");
                    foreach (var name in ProfileEntries)
                    {
                        var source = Path.Combine(PreviousProfile, name);
                        if (File.Exists(source) || Directory.Exists(source))
                            CopyEntry(source, Path.Combine(Profile, name), created, token);
                    }
                }
                return Extract(work);
            });
            token.ThrowIfCancellationRequested();
            string args = "/VERYSILENT /NORESTART /DIR=\"" + App + "\" /TASKS=\"" + (DesktopIcon ? "desktopicon" : "!desktopicon") + "\"";
            var start = new ProcessStartInfo(setup, args) { UseShellExecute = false, WorkingDirectory = work };
            start.EnvironmentVariables["DIARY_SETUP_SESSION"] = work;
            start.EnvironmentVariables["DIARY_SETUP_PROFILE"] = Profile;
            using (var engine = Process.Start(start))
            {
                bool notified = false;
                string status = Path.Combine(work, "progress");
                while (!engine.HasExited)
                {
                    try
                    {
                        if (token.IsCancellationRequested && !notified)
                        {
                            File.WriteAllText(Path.Combine(work, "cancel"), "");
                            notified = true;
                        }
                        int percent;
                        if (File.Exists(status))
                            using (var stream = File.Open(status, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
                            using (var reader = new StreamReader(stream))
                                if (Int32.TryParse(reader.ReadToEnd(), out percent))
                                    progress(Math.Min(99, percent));
                    }
                    catch (IOException) { } // Inno is updating the file.
                    await Task.Delay(100);
                }
                if (engine.ExitCode != 0)
                {
                    token.ThrowIfCancellationRequested();
                    throw new IOException("Установку не удалось завершить. Код Inno Setup: " + engine.ExitCode);
                }
                created.Clear();
            }
        }
        finally
        {
            Clean(work);
            foreach (string path in created)
            {
                try
                {
                    if (Directory.Exists(path)) Directory.Delete(path);
                    else File.Delete(path);
                }
                catch (IOException) { }
                catch (UnauthorizedAccessException) { }
            }
        }
    }
}
