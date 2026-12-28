using Microsoft.Win32;
using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Markup;
using System.Windows.Media;

internal sealed class Wizard
{
    internal readonly Window Window;
    readonly Installation setup = new Installation();
    readonly Stopwatch clock = new Stopwatch();
    CancellationTokenSource cancellation;
    bool dark, finished;
    internal T Find<T>(string name) where T : class { return (T)Window.FindName(name); }
    Button Button(string name) { return Find<Button>(name); }
    TextBlock Label(string name) { return Find<TextBlock>(name); }

    [STAThread]
    static int Main(string[] args)
    {
        try
        {
            if (args.Any(arg => arg.Equals("/silent", StringComparison.OrdinalIgnoreCase) ||
                                arg.Equals("/verysilent", StringComparison.OrdinalIgnoreCase) ||
                                arg == "/?" || arg.Equals("/help", StringComparison.OrdinalIgnoreCase)))
            {
                string raw = Environment.CommandLine;
                int end = raw[0] == '"' ? raw.IndexOf('"', 1) : raw.IndexOf(' ');
                return Installation.CommandLineInstall(raw.Substring(end + 1));
            }
            bool first;
            using (var mutex = new Mutex(true, @"Local\DiaryWizard-B82E7FDD", out first))
            {
                if (!first) return 1;
                var app = new Application();
                var wizard = new Wizard();
                app.Run(wizard.Window);
                return wizard.finished ? 0 : 2;
            }
        }
        catch (Exception ex)
        {
            MessageBox.Show(ex.Message, "Установка Дневника", MessageBoxButton.OK, MessageBoxImage.Error);
            return 1;
        }
    }

    internal Wizard()
    {
        using (var xaml = Assembly.GetExecutingAssembly().GetManifestResourceStream("Wizard.xaml"))
            Window = (Window)XamlReader.Load(xaml);
        var area = SystemParameters.WorkArea;
        double scale = Math.Min(1, Math.Min((area.Width - 16) / Window.Width, (area.Height - 16) / Window.Height));
        Window.Width *= scale;
        Window.Height *= scale;
        ApplyTheme(Equals(Registry.GetValue(@"HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
                                            "AppsUseLightTheme", 1), 0));
        Button("Theme").Click += (s, e) => ApplyTheme(!dark);
        Button("Minimize").Click += (s, e) => Window.WindowState = WindowState.Minimized;
        Button("Exit").Click += (s, e) => Window.Close();
        Button("Secondary").Click += (s, e) => Window.Close();
        Button("ChooseApp").Click += (s, e) => Browse(false);
        Button("ChooseProfile").Click += (s, e) => Browse(true);
        Button("Primary").Click += (s, e) => InstallOrLaunch();
        Find<DockPanel>("TitleBar").MouseLeftButtonDown += (s, e) => Window.DragMove();
        Window.PreviewKeyDown += (s, e) => { if (e.Key == System.Windows.Input.Key.Escape) Window.Close(); };
        Window.Closing += (s, e) => {
            var pending = cancellation;
            if (pending == null) return;
            e.Cancel = true;
            // The engine can finish while the confirmation's modal loop is running.
            if (!pending.IsCancellationRequested && Confirm("Отменить установку Дневника?") && pending == cancellation)
            {
                pending.Cancel();
                Button("Secondary").IsEnabled = false;
                Label("Operation").Text = "Отмена установки…";
                Label("Remaining").Text = "";
            }
        };
        DisplayFolder(false);
        DisplayFolder(true);
        Find<CheckBox>("Shortcut").IsChecked = setup.DesktopIcon;
        ShowOptions();
    }

    internal void ApplyTheme(bool night)
    {
        dark = night;
        Brush("Panel", "#FFFBFF", "#1B1A22");
        Brush("Surface", "#F0ECF9", "#292832");
        Brush("Ink", "#1D1B25", "#F5EFF0");
        Brush("Muted", "#555263", "#C9C4D4");
        Brush("Divider", "#DCD6EA", "#494653");
        Brush("Accent", "#5744B9", "#CABCFF");
        Brush("OnAccent", "#FFFFFF", "#2B126D");
        Brush("Tonal", "#E5DDFC", "#473E60");
        Brush("OnTonal", "#49349F", "#D8CAFF");
        Find<UIElement>("Sun").Visibility = dark ? Visibility.Visible : Visibility.Collapsed;
        Find<UIElement>("Moon").Visibility = dark ? Visibility.Collapsed : Visibility.Visible;
        var theme = Button("Theme");
        theme.ToolTip = dark ? "Светлая тема" : "Тёмная тема";
        System.Windows.Automation.AutomationProperties.SetName(theme, (string)theme.ToolTip);
    }

    void Brush(string key, string day, string night)
    {
        Window.Resources[key] = new SolidColorBrush((Color)ColorConverter.ConvertFromString(dark ? night : day));
    }

    bool Confirm(string question)
    {
        return MessageBox.Show(Window, question, Window.Title, MessageBoxButton.YesNo, MessageBoxImage.Question,
            MessageBoxResult.No) == MessageBoxResult.Yes;
    }

    void Error(Exception ex)
    {
        MessageBox.Show(Window, ex.Message, Window.Title, MessageBoxButton.OK, MessageBoxImage.Warning);
    }

    void DisplayFolder(bool profile)
    {
        var label = Label(profile ? "ProfilePath" : "AppPath");
        string path = profile ? setup.Profile : setup.App;
        label.ToolTip = path;
        string local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        if (path.StartsWith(local + "\\", StringComparison.OrdinalIgnoreCase))
            path = "%LOCALAPPDATA%" + path.Substring(local.Length);
        if (path.Length > 42)
            path = Path.GetPathRoot(path) + "…\\" + Path.GetFileName(path);
        label.Text = path;
    }

    void Browse(bool profile)
    {
        try
        {
            var path = FolderPicker.Choose(new WindowInteropHelper(Window).Handle,
                profile ? "Папка данных Дневника" : "Папка установки Дневника", profile ? setup.Profile : setup.App);
            if (profile) setup.Profile = path;
            else setup.App = path;
            DisplayFolder(profile);
        }
        catch (Exception ex) { Error(ex); }
    }

    void ShowOptions()
    {
        bool update = setup.PreviousVersion != null && new Version(setup.PreviousVersion) < new Version(Installation.Version.ToString(3));
        Label("Heading").Text = update ? "Обновление Дневника" : "Установка Дневника";
        Label("Subtitle").Text = update ? setup.PreviousVersion + "  →  " + Installation.Version.ToString(3)
            : "Задачи, заметки и календарь в одном месте.";
        Label("Action").Text = update ? "Обновить" : "Установить";
        Find<UIElement>("Options").Visibility = Visibility.Visible;
        Find<UIElement>("Progress").Visibility = Visibility.Collapsed;
        Button("Primary").Visibility = Visibility.Visible;
        Button("Secondary").IsEnabled = true;
    }

    internal void ShowProgress(bool copying)
    {
        Find<UIElement>("Options").Visibility = Visibility.Collapsed;
        Find<UIElement>("Progress").Visibility = Visibility.Visible;
        Button("Primary").Visibility = Visibility.Collapsed;
        Label("Subtitle").Text = "Идёт установка приложения.";
        Label("Operation").Text = copying ? "Копирование профиля…" : "Подготовка файлов…";
        Label("Percent").Text = "0%";
        Label("Remaining").Text = "";
        Find<ProgressBar>("Bar").Value = 0;
        clock.Restart();
    }

    internal void SetProgress(int percent)
    {
        if (cancellation != null && cancellation.IsCancellationRequested) return;
        Label("Operation").Text = percent >= 99 ? "Завершение установки…" : "Копирование файлов";
        Label("Percent").Text = percent + "%";
        Find<ProgressBar>("Bar").Value = percent;
        Label("Remaining").Text = percent < 5 || percent >= 99 ? "" :
            "Осталось около " + Math.Max(1, (int)Math.Ceiling(clock.Elapsed.TotalSeconds * (100 - percent) / percent)) + " с";
    }

    internal void ShowFinished()
    {
        finished = true;
        Find<UIElement>("Header").Visibility = Visibility.Collapsed;
        Find<UIElement>("Progress").Visibility = Visibility.Collapsed;
        Find<UIElement>("Finished").Visibility = Visibility.Visible;
        Label("Action").Text = "Запустить Дневник";
        Button("Primary").Visibility = Visibility.Visible;
        Button("Secondary").IsEnabled = true;
        Button("Secondary").Content = "Закрыть";
    }

    async void InstallOrLaunch()
    {
        if (cancellation != null) return;
        try
        {
            if (finished)
            {
                Process.Start(new ProcessStartInfo(setup.Launcher) { WorkingDirectory = Path.GetDirectoryName(setup.Launcher) });
                Window.Close();
                return;
            }
            setup.DesktopIcon = Find<CheckBox>("Shortcut").IsChecked == true;
            setup.Validate();
            bool copy = setup.NeedsCopy;
            if (copy && !Confirm("Скопировать записи, вложения, настройки и ключи доступа в новую папку?\n\n" +
                                 setup.Profile + "\n\nИсходные файлы останутся в прежней папке.")) return;
            cancellation = new CancellationTokenSource();
            ShowProgress(copy);
            await setup.Run(SetProgress, cancellation.Token);
            ShowFinished();
        }
        catch (OperationCanceledException) { ShowOptions(); }
        catch (Exception ex)
        {
            if (!finished) ShowOptions();
            Error(ex);
        }
        finally
        {
            if (cancellation != null) cancellation.Dispose();
            cancellation = null;
        }
    }
}
