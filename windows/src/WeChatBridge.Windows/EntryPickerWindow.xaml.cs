using System.Drawing;
using System.Globalization;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Threading;
using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Core.Delivery;

namespace WeChatBridge.Windows;

/// <summary>What the share-entry picker answered.</summary>
public enum EntryPickerAnswerKind
{
    Picked,
    Cancelled,
    Expired,
}

/// <summary>
/// One row of the 「微信流」 picker: a built-in destination (action, no target)
/// or one of the user's own apps (action = Custom, target set).
/// </summary>
public sealed record EntryPickerOption(ShareAction Action, ForwardTarget? Target, string? Detail);

public sealed record EntryPickerAnswer(EntryPickerAnswerKind Kind, ShareAction? Action, ForwardTarget? Target)
{
    public static EntryPickerAnswer Picked(ShareAction action, ForwardTarget? target) =>
        new(EntryPickerAnswerKind.Picked, action, target);

    public static EntryPickerAnswer Cancelled { get; } = new(EntryPickerAnswerKind.Cancelled, null, null);

    public static EntryPickerAnswer Expired { get; } = new(EntryPickerAnswerKind.Expired, null, null);
}

/// <summary>
/// The panel 「微信流」 opens: the single share-sheet entry the sparse package
/// registers forwards here, and this is where the 入口 pane's switches become
/// visible in the share flow — only enabled rows are listed.
///
/// Same interaction grammar as <see cref="TargetPickerWindow"/>: near-cursor
/// placement, digit shortcuts, Esc cancels, and an expiration tied to
/// <see cref="BatchIntent.FreshnessWindow"/> so an unanswered share cannot
/// paste into whatever the user has opened since.
/// </summary>
public partial class EntryPickerWindow : Window
{
    private TaskCompletionSource<EntryPickerAnswer> _completion =
        new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly DispatcherTimer _deadline;
    private IReadOnlyList<EntryPickerOption> _options;
    private CancellationTokenRegistration _cancelReg;
    private bool _closed;
    private bool _reusable;
    private bool _shownOnce;
    [ThreadStatic] private static EntryPickerWindow? _pooled;
    private static DateTime? _languageStamp;

    /// <summary>Whether a prewarmed instance is currently held in the thread-local pool.</summary>
    internal static bool HasPooledWindow => _pooled is { _closed: false };

    /// <summary>Dismisses the panel as cancelled, returning it to the reuse pool when possible.</summary>
    internal void Dismiss()
    {
        if (Dispatcher.CheckAccess())
            Finish(EntryPickerAnswer.Cancelled);
        else
            Dispatcher.BeginInvoke(() => Finish(EntryPickerAnswer.Cancelled));
    }

    /// <summary>Disposes any pooled instance on the current dispatcher thread (used by tests).</summary>
    internal static void ClearPoolForTest()
    {
        if (_pooled is { } pooled)
        {
            _pooled = null;
            pooled._reusable = false;
            if (!pooled._closed)
                pooled.Close();
        }
    }

    /// <summary>The share's payload as one line under the title — file name and size.</summary>
    public static readonly DependencyProperty ContextLineProperty =
        DependencyProperty.Register(
            nameof(ContextLine), typeof(string), typeof(EntryPickerWindow),
            new PropertyMetadata(null));

    public string? ContextLine
    {
        get => (string?)GetValue(ContextLineProperty);
        set => SetValue(ContextLineProperty, value);
    }

    /// <summary>Whether the share's files are still arriving — drives the marquee strip under the title.</summary>
    public static readonly DependencyProperty IsReceivingProperty =
        DependencyProperty.Register(
            nameof(IsReceiving), typeof(bool), typeof(EntryPickerWindow),
            new PropertyMetadata(false));

    public bool IsReceiving
    {
        get => (bool)GetValue(IsReceivingProperty);
        set => SetValue(IsReceivingProperty, value);
    }

    /// <summary>Fills the header's payload line later — the helper learns the file name only once WeChat hands the share over. Landing the real line also clears the receiving strip.</summary>
    public void SetContext(string? text) =>
        Dispatcher.Invoke(() =>
        {
            ContextLine = string.IsNullOrWhiteSpace(text) ? null : text;
            IsReceiving = false;
        });

    public EntryPickerWindow(IReadOnlyList<EntryPickerOption> options)
    {
        _options = options;
        FloatingPicker.Prepare(this);
        SyncLanguage();
        InitializeComponent();
        BindOptions(options);
        _deadline = FloatingPicker.Arm(this, Root, () => Finish(EntryPickerAnswer.Expired));
        PreviewKeyDown += (_, e) => FloatingPicker.OnKey(e, EntryList, FinishAt,
            Confirm, () => Finish(EntryPickerAnswer.Cancelled));
        Closed += (_, _) =>
        {
            _closed = true;
            if (ReferenceEquals(_pooled, this))
                _pooled = null;
            Finish(EntryPickerAnswer.Cancelled);
        };
    }

    private void BindOptions(IReadOnlyList<EntryPickerOption> options)
    {
        _options = options;
        EntryList.ItemsSource = options
            .Select((option, index) => new Row(option, index))
            .ToList();
        EntryList.SelectedIndex = options.Count > 0 ? 0 : -1;
    }

    /// <summary>
    /// Returns the prewarmed hidden panel when available (reusing its HWND and
    /// visual tree so warm shares skip Win32 window creation), or allocates a
    /// fresh reusable one.
    /// </summary>
    public static EntryPickerWindow Acquire(IReadOnlyList<EntryPickerOption> options)
    {
        if (SyncLanguage() && _pooled is { _closed: false } stale)
        {
            _pooled = null;
            stale._reusable = false;
            stale.Close();
        }
        if (_pooled is { _closed: false } cached)
        {
            _pooled = null;
            FloatingPicker.Mark(cached, "ctor");
            cached._completion = new(TaskCreationOptions.RunContinuationsAsynchronously);
            cached.ContextLine = null;
            cached.IsReceiving = false;
            cached.BindOptions(options);
            return cached;
        }
        return new EntryPickerWindow(options) { _reusable = true };
    }

    /// <summary>
    /// Pays the panel's first-open costs ahead of the first share and keeps the
    /// warmed HWND hidden in the pool so the next share opens in milliseconds.
    /// Safe on any STA dispatcher; never throws.
    /// </summary>
    public static void Prewarm()
    {
        if (_pooled is { _closed: false })
            return;
        FloatingPicker.Prewarm(
            () => new EntryPickerWindow([new(ShareAction.Clipboard, null, null)]) { _reusable = true },
            onReady: w =>
            {
                var picker = (EntryPickerWindow)w;
                picker._shownOnce = true;
                if (_pooled is null && !picker._closed)
                    _pooled = picker;
                else
                {
                    picker._reusable = false;
                    picker.Close();
                }
            });
    }

    /// <summary>
    /// The share-target helper has no App to set the language. A stat per open
    /// keeps a resident keeper in step with 设置 without parsing settings.json
    /// on the UI thread every time a panel opens. Returns true when reloaded.
    /// </summary>
    private static bool SyncLanguage()
    {
        var path = Path.Combine(ConfigStore.DefaultDirectory, AppSettings.FileName);
        var stamp = File.Exists(path) ? File.GetLastWriteTimeUtc(path) : DateTime.MinValue;
        if (stamp == _languageStamp)
            return false;
        _languageStamp = stamp;
        L10n.Language = new AppSettingsStore().Load().Language;
        return true;
    }

    /// <summary>Shows the panel near the cursor and completes with the pick.</summary>
    public static Task<EntryPickerAnswer> ChooseAsync(
        IReadOnlyList<EntryPickerOption> options,
        CancellationToken cancellationToken = default,
        Window? owner = null,
        string? contextLine = null)
    {
        var window = Acquire(options);
        if (contextLine is not null)
            window.ContextLine = contextLine;
        return window.ShowAndAwait(cancellationToken, owner);
    }

    /// <summary>
    /// The instance half of <see cref="ChooseAsync"/>: the share-target helper
    /// keeps the window reference so it can update <see cref="ContextLine"/>
    /// while the user is still reading the panel.
    /// </summary>
    public Task<EntryPickerAnswer> ShowAndAwait(
        CancellationToken cancellationToken = default,
        Window? owner = null)
    {
        var reused = _shownOnce;
        _shownOnce = true;
        _cancelReg = cancellationToken.Register(() =>
            Dispatcher.BeginInvoke(() => Finish(EntryPickerAnswer.Cancelled)));
        FloatingPicker.Present(this, EntryList, _deadline, CancellationToken.None, owner, reused);
        return _completion.Task;
    }

    private void OnRowClicked(object sender, MouseButtonEventArgs e)
    {
        if (sender is ListBoxItem { Content: Row row })
            Finish(EntryPickerAnswer.Picked(row.Option.Action, row.Option.Target));
    }

    private void OnCloseClicked(object sender, RoutedEventArgs e) =>
        Finish(EntryPickerAnswer.Cancelled);

    private void Confirm()
    {
        if (EntryList.SelectedItem is Row row)
        {
            Finish(EntryPickerAnswer.Picked(row.Option.Action, row.Option.Target));
            return;
        }
        Finish(EntryPickerAnswer.Cancelled);
    }

    private bool FinishAt(int index)
    {
        if (index < 0 || index >= _options.Count)
            return false;
        var option = _options[index];
        Finish(EntryPickerAnswer.Picked(option.Action, option.Target));
        return true;
    }

    private void Finish(EntryPickerAnswer answer)
    {
        if (!_completion.TrySetResult(answer))
            return;
        _deadline.Stop();
        _cancelReg.Dispose();
        _cancelReg = default;
        if (_reusable && !_closed)
        {
            Hide();
            Owner = null;
            Left = Top = -10000;
            _pooled ??= this;
            return;
        }
        if (!_closed)
            Close();
    }

    /// <summary>
    /// Row wrapper: the digit on the right edge is the shortcut. Logo lookup is
    /// layered — an installed app's official mark first, the Segoe glyph for
    /// entries that are not apps (clipboard, custom, the hub itself), and the
    /// letter badge only when nothing else applies.
    /// </summary>
    private sealed class Row(EntryPickerOption option, int index)
    {
        public EntryPickerOption Option { get; } = option;
        public ShareAction Action => Option.Action;
        public ForwardTarget? Target => Option.Target;

        /// <summary>The row's own words: built-ins keep their share-menu verb,
        /// custom targets name themselves.</summary>
        public string Title =>
            Target?.DisplayName ?? Action.EntryTitle();

        /// <summary>A one-line hint — built-ins say what they do, customs their id.</summary>
        public string? Detail =>
            Option.Detail ?? Target?.BundleIdentifier;

        /// <summary>Logo PNG path or extracted exe icon — built-in or custom.</summary>
        public object? Logo { get; } = option.Target is { } target
            ? AppLogos.IconFor(target)
            : AppLogos.PathFor(option.Action);

        /// <summary>
        /// Segoe Fluent/MDL2 codepoint for entries with no real icon to show:
        /// clipboard, custom-target rows without a known logo, and the hub
        /// row itself. Empty when <see cref="Logo"/> or the letter badge
        /// carries the row.
        /// </summary>
        public string Glyph => Option switch
        {
            { Action: ShareAction.Clipboard } => "",     // Copy
            { Action: ShareAction.Hub } => "",           // Send
            { Action: ShareAction.Custom, Target: not null } when
                Logo is null => "", // AppIconDefault
            { Action: ShareAction.Custom } => "",
            _ => string.Empty,
        };

        /// <summary>Letter-badge fallback only when neither a logo nor a glyph exists.</summary>
        public string Initial =>
            Title.Length > 0 ? Title[..1].ToUpperInvariant() : "?";

        public bool HasGlyph => Glyph.Length > 0;
        public bool HasLogo => Logo is not null;
        public bool HasBadge => !HasLogo && !HasGlyph;

        public string Shortcut =>
            index < 9 ? (index + 1).ToString(CultureInfo.InvariantCulture) : string.Empty;
    }
}

/// <summary>
/// What the entry, scene and target pickers share: one theme parse per UI
/// thread, the off-screen start and near-pointer placement, the entrance
/// settle, the keyboard grammar and the share's deadline. It lives in this file
/// because the share-target helper links it — nothing here may depend on the
/// main app's App.xaml.
/// </summary>
internal static class FloatingPicker
{
    private static readonly Uri ThemeSource =
        new("pack://application:,,,/WeChatBridge.Windows;component/Themes/AppTheme.xaml", UriKind.Absolute);
    private static readonly object PrewarmTag = new();

    [ThreadStatic] private static ResourceDictionary? _theme;
    [ThreadStatic] private static bool _prewarming;

    /// <summary>
    /// Merged into each picker's own resources: the main app also holds it at
    /// Application level, but the share-target helper has no App.xaml. Parsed
    /// once — re-reading the whole palette was a large part of every open.
    /// </summary>
    internal static ResourceDictionary Theme =>
        _theme ??= new ResourceDictionary { Source = ThemeSource };

    /// <summary>Before InitializeComponent: its StaticResource lookups resolve during the load.</summary>
    internal static void Prepare(Window window)
    {
        Mark(window, "ctor");
        window.Resources.MergedDictionaries.Add(Theme);
    }

    /// <summary>
    /// After InitializeComponent. The panel starts off-screen — the real position
    /// needs Show's size and DPI — and renders at full opacity on frame one so
    /// there is zero fade-in latency. Returns the deadline tied to
    /// <see cref="BatchIntent.FreshnessWindow"/>.
    /// </summary>
    internal static DispatcherTimer Arm(Window window, FrameworkElement panel, Action expire)
    {
        _ = panel;
        window.ContentRendered += (_, _) =>
        {
            Mark(window, "rendered");
            Mark(window, "opaque");
        };
        window.Left = window.Top = -10000;
        var deadline = new DispatcherTimer { Interval = BatchIntent.FreshnessWindow };
        deadline.Tick += (_, _) => expire();
        return deadline;
    }

    /// <summary>
    /// Shows the panel beside the pointer and hands it the keyboard. The owner
    /// is assigned only when it already has a handle: WPF throws for an owner
    /// that was never shown — the tray-resident main window is exactly that
    /// until the user opens settings once.
    /// </summary>
    internal static void Present(Window window, ListBox list, DispatcherTimer deadline,
        CancellationToken cancellationToken, Window? owner, bool reused = false)
    {
        if (owner is not null && new WindowInteropHelper(owner).Handle != IntPtr.Zero)
            window.Owner = owner;
        if (cancellationToken.CanBeCanceled)
            cancellationToken.Register(() => window.Dispatcher.BeginInvoke(window.Close));
        deadline.Start();
        Mark(window, "show");
        window.Show();
        if (reused)
            window.UpdateLayout();
        PositionNearCursor(window);
        window.Activate();
        list.Focus();
        if (reused)
        {
            window.Dispatcher.BeginInvoke(() =>
            {
                Mark(window, "rendered");
                Mark(window, "opaque");
            }, DispatcherPriority.Render);
        }
    }

    /// <summary>
    /// A question about a click belongs next to that click, the way a context
    /// menu does — <see cref="PointerPlacement.Frame"/> hangs the panel
    /// below-right of the pointer, flipping sides rather than covering it.
    /// </summary>
    private static void PositionNearCursor(Window window)
    {
        if (!GetCursorPos(out var point))
            return;
        var toDip = PresentationSource.FromVisual(window)?.CompositionTarget?.TransformFromDevice
                    ?? Matrix.Identity;
        var dip = toDip.Transform(new System.Windows.Point(point.X, point.Y));
        var workArea = SystemParameters.WorkArea;
        var frame = PointerPlacement.Frame(
            new SizeF((float)window.ActualWidth, (float)window.ActualHeight),
            new PointF((float)dip.X, (float)dip.Y),
            new RectangleF(
                (float)workArea.Left, (float)workArea.Top,
                (float)workArea.Width, (float)workArea.Height));
        window.Left = frame.Left;
        window.Top = frame.Top;
    }

    /// <summary>
    /// The keyboard grammar: ↑/↓ move without wrapping, Return confirms and Esc
    /// cancels when the panel says so, and 1–9 go to the row that prints the
    /// digit. A modified digit is somebody else's shortcut, and an out-of-range
    /// one is ignored rather than read as anything.
    /// </summary>
    internal static void OnKey(KeyEventArgs e, ListBox list, Func<int, bool> digit,
        Action? confirm = null, Action? cancel = null)
    {
        switch (e.Key)
        {
            case Key.Down or Key.Up when list.Items.Count > 0:
                var next = Math.Clamp(list.SelectedIndex + (e.Key == Key.Down ? 1 : -1), 0, list.Items.Count - 1);
                list.SelectedIndex = next;
                list.ScrollIntoView(list.Items[next]);
                break;
            case Key.Down or Key.Up:
                break;
            case Key.Return when confirm is not null: // main and keypad Enter share this value
                confirm();
                break;
            case Key.Escape when cancel is not null:
                cancel();
                break;
            default:
                var row = Keyboard.Modifiers != ModifierKeys.None ? 0 : e.Key switch
                {
                    >= Key.D1 and <= Key.D9 => e.Key - Key.D1 + 1,
                    >= Key.NumPad1 and <= Key.NumPad9 => e.Key - Key.NumPad1 + 1,
                    _ => 0,
                };
                if (row == 0 || !digit(row - 1))
                    return;
                break;
        }
        e.Handled = true;
    }

    /// <summary>
    /// A picker's first open pays the theme parse, BAML load, JIT, HwndSource and
    /// render-tier setup. Paying them while nobody waits — a real Show that is
    /// off-screen, transparent and never activated, closed once the dispatcher
    /// idles after its first frame — leaves the share's panel only its own rows
    /// to build. Warm-up only: a failure here is the real open's to report.
    /// </summary>
    internal static void Prewarm(Func<Window> create, Action<Window>? onReady = null)
    {
        try
        {
            Window window;
            _prewarming = true;
            try { window = create(); }
            finally { _prewarming = false; }
            window.Tag = PrewarmTag;
            window.ShowActivated = false;
            window.Opacity = 0;
            window.Show();
            window.Dispatcher.BeginInvoke(() =>
            {
                if (onReady is not null)
                {
                    window.Hide();
                    window.Tag = null;
                    window.Opacity = 1;
                    window.ShowActivated = true;
                    window.Left = window.Top = -10000;
                    onReady(window);
                }
                else
                {
                    window.Close();
                }
            }, DispatcherPriority.ApplicationIdle);
        }
        catch
        {
            // Nothing was waiting on it.
        }
    }

    /// <summary>Bench probes (<see cref="PerfTrace"/>): picker.* for the entry panel, popup.* for the rest; warm-ups stay silent.</summary>
    internal static void Mark(Window window, string stage)
    {
        if (PerfTrace.Enabled && !_prewarming && !ReferenceEquals(window.Tag, PrewarmTag))
            PerfTrace.Mark((window is EntryPickerWindow ? "picker." : "popup.") + stage, window.GetType().Name);
    }

    [DllImport("user32.dll")]
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetCursorPos(out CursorPoint lpPoint);

    [StructLayout(LayoutKind.Sequential)]
    private struct CursorPoint
    {
        public int X;
        public int Y;
    }
}
