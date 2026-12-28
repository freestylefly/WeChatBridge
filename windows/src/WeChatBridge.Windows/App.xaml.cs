using System.Threading;
using System.Windows;
using System.Windows.Threading;
using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Onboarding;
using WeChatBridge.Windows.Services;

namespace WeChatBridge.Windows;

public partial class App : Application
{
    public App() => L10n.Language = new AppSettingsStore().Load().Language;
    private const string MutexName = "Local\\WeChatBridge.Windows.Main";
    private const string ChangeEventName = "Local\\WeChatBridge.Windows.InboxChanged";
    /// <summary>
    /// A second *interactive* launch asks for the window. Kept separate from
    /// <see cref="ChangeEventName"/>: a share must never pull our window to the
    /// front — the delivery engine is busy foregrounding the target app, and a
    /// window that grabs focus mid-paste steals the Ctrl+V.
    /// </summary>
    private const string ForegroundEventName = "Local\\WeChatBridge.Windows.Foreground";
    /// <summary>
    /// The helper's "a batch is staged, the pick is still open" signal — the
    /// cue to start the scene reads inside the user's decision time. Distinct
    /// from <see cref="ChangeEventName"/>: that one means "committed, reload".
    /// </summary>
    private const string PrefetchEventName = PrefetchHint.EventName;

    private Mutex? _mutex;
    private EventWaitHandle? _changeEvent;
    private EventWaitHandle? _foregroundEvent;
    private EventWaitHandle? _prefetchEvent;
    private EventWaitHandle? _collectionImportEvent;
    private CancellationTokenSource? _shutdown;
    private InboxPaths? _paths;
    private MainViewModel? _model;
    private TrayIconService? _tray;
    private SharePipeServer? _sharePipeServer;

    protected override void OnStartup(StartupEventArgs e)
    {
        PerfTrace.Mark("main.startup");
        base.OnStartup(e);
        _paths = new InboxPaths();
        _paths.EnsureCreated();

        // Dev/self-test hook: `WeChatBridge.Windows.exe --picker-preview` opens
        // a sample EntryPickerWindow without contending for the single-instance mutex.
        if (e.Args.Any(a => string.Equals(a, "--picker-preview", StringComparison.OrdinalIgnoreCase)))
        {
            ShutdownMode = ShutdownMode.OnExplicitShutdown;
            _ = RunPickerPreviewAsync(_paths);
            return;
        }

        var background = e.Args.Any(a => string.Equals(a, "--background", StringComparison.OrdinalIgnoreCase));
        bool createdNew;
        try
        {
            _mutex = new Mutex(initiallyOwned: true, MutexName, out createdNew);
        }
        catch (UnauthorizedAccessException error)
        {
            InboxLogger.Write(_paths, "检测到已有更高权限（管理员）微信流实例正在运行，当前实例将退出。", error);
            if (!background)
            {
                MessageBox.Show(
                    "微信流正在以管理员身份运行，请从系统托盘打开已有窗口。",
                    "微信流",
                    MessageBoxButton.OK,
                    MessageBoxImage.Information);
            }
            Shutdown();
            return;
        }
        if (!createdNew)
        {
            // A share that arrives while we are running spawns a second
            // --background instance (the helper always launches us). It must
            // exit quietly — foregrounding belongs to interactive launches
            // only, otherwise every share would steal focus mid-delivery.
            if (!background)
                SignalExistingInstance();
            Shutdown();
            return;
        }

        // Debris from a helper that was killed mid-copy. Swept by the owning instance
        // only, and it runs long after any such copy would have died. Matches the macOS
        // app, which prunes on start for the same reason.
        _paths.PruneStaging();

        _changeEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ChangeEventName);
        _foregroundEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ForegroundEventName);
        _prefetchEvent = new EventWaitHandle(false, EventResetMode.AutoReset, PrefetchEventName);
        _collectionImportEvent = new EventWaitHandle(false, EventResetMode.AutoReset, CollectionImportProgress.EventName);
        _shutdown = new CancellationTokenSource();
        var requestedBatch = ReadArgument(e.Args, "--batch-id");
        var model = new MainViewModel(_paths);
        _model = model;
        var window = new MainWindow(model, requestedBatch);
        MainWindow = window;
        // The tray exists in every instance — it is the resident process's
        // only chrome when the window is hidden.
        _tray = new TrayIconService(model, () => window, Shutdown);
        // Closing the window hides it to the tray; the share relay must stay
        // resident, so only the tray's 退出 really ends the process.
        ShutdownMode = ShutdownMode.OnExplicitShutdown;
        // Start listening on the share pipe immediately so a cold --background
        // launch triggered by WeChatBridge.ShareTarget.exe accepts the share
        // with minimal wait.
        _sharePipeServer = new SharePipeServer(
            _paths,
            Dispatcher,
            onRefreshBatches: () => window.RefreshBatches(),
            onPrefetchStaged: staged => model.PrefetchStaged(staged),
            onRefreshImportProgress: () => model.RefreshImportProgress());
        _sharePipeServer.Start();
        // The share helper launches us with --background purely so the fresh
        // intent is consumed and the forward runs. Showing the window here
        // would fight the target app for the foreground — and the guide must
        // never pop mid-share either.
        if (!background)
        {
            window.Show();
            if (new OnboardingStateStore().NeedsOnboarding())
                new OnboardingWindow(model) { Owner = window }.Show();
            CompatLayerStatus.PromptCleanupIfLeftover(window);
        }
        // MainWindow's inbox load rides the Loaded event — a hidden window
        // never raises it, so a background launch must load explicitly or it
        // would idle forever with intents unconsumed (seen live 2026-09-25:
        // helper relaunched us hidden and two shares were never delivered).
        Dispatcher.BeginInvoke(() =>
        {
            // A hint can predate this process — the share that launched us
            // staged while we were still starting. Draining it here starts
            // the scene reads before Reload announces the batch.
            model.RefreshImportProgress();
            model.ConsumePrefetchHint();
            // A shown window loads in its own Loaded handler, which runs after
            // this; only a hidden one needs the load here.
            if (background)
            {
                model.RebuildEntries();
                window.RefreshBatches();
            }
            PerfTrace.Mark("main.ready");
            // Once idle: sync the skill library (scene prompts point agents at
            // it) and pay both the entry and scene panels' cold open before a
            // share needs them.
            Dispatcher.BeginInvoke(() =>
            {
                _ = model.Skills;
                EntryPickerWindow.Prewarm();
                ScenePickerWindow.Prewarm();
                SharePipeServer.WarmSerializers();
            }, DispatcherPriority.ApplicationIdle);
        });
        _ = WaitForChangesAsync(_paths, _shutdown.Token);
        // Delayed (15s) silent daily update check — runs for both interactive
        // and --background resident launches without ever popping a dialog or
        // stealing focus during WeChat forwarding.
        _ = model.RunDelayedAutoUpdateCheckAsync(_shutdown.Token);
    }

    /// <summary>
    /// 通用页's 重新运行设置向导 — the macOS SettingsActions.restartOnboarding
    /// port. A finished guide restarts at the top; the completion flag stays
    /// so the next launch does not think the app was never introduced.
    /// </summary>
    public void RestartOnboarding()
    {
        var store = new OnboardingStateStore();
        var state = store.Load();
        if (state.Step != 0)
        {
            state.Step = 0;
            store.Save(state);
        }
        if (_model is not null)
            new OnboardingWindow(_model, store) { Owner = MainWindow }.Show();
    }

    protected override void OnExit(ExitEventArgs e)
    {
        _sharePipeServer?.Dispose();
        _tray?.Dispose();
        _model?.DisposeServices();
        _shutdown?.Cancel();
        _changeEvent?.Dispose();
        _foregroundEvent?.Dispose();
        _prefetchEvent?.Dispose();
        _collectionImportEvent?.Dispose();
        if (_mutex is not null)
        {
            try { _mutex.ReleaseMutex(); } catch (ApplicationException) { }
            _mutex.Dispose();
        }
        base.OnExit(e);
    }

    private static readonly string[] SignalNames = ["change", "foreground", "prefetch", "import"];

    /// <summary>
    /// Runs on the dispatcher; only the waits and the fallback scan go to the
    /// thread pool — the scan touches every Ready batch's files, and the UI
    /// thread is the one that has to draw the share's popup.
    /// </summary>
    private async Task WaitForChangesAsync(InboxPaths paths, CancellationToken cancellationToken)
    {
        var watcherReader = new InboxReader(paths);
        WaitHandle[] handles = [_changeEvent!, _foregroundEvent!, _prefetchEvent!, _collectionImportEvent!];
        string? lastSnapshotFingerprint = null;
        var timeoutTicks = 0;

        while (!cancellationToken.IsCancellationRequested)
        {
            try
            {
                var signalled = await Task.Run(() => WaitHandle.WaitAny(handles, 500), cancellationToken);
                if (cancellationToken.IsCancellationRequested) return;
                if (signalled == WaitHandle.WaitTimeout)
                {
                    if (_model?.ImportProgress is not null) _model.RefreshImportProgress();
                    // Fallback inbox scan (~1.5s): recovers from missed EventWaitHandle signals,
                    // including UIPI/elevated-host privilege mismatches or compat-layer direct writes.
                    if (++timeoutTicks < 3)
                        continue;
                    timeoutTicks = 0;
                    var snapshot = await Task.Run(watcherReader.CapturePendingSnapshot, cancellationToken);
                    var changed = snapshot.HasUnprocessedReady
                        || snapshot.HasFailures
                        || (lastSnapshotFingerprint is not null
                            && !string.Equals(snapshot.Fingerprint, lastSnapshotFingerprint, StringComparison.Ordinal));
                    lastSnapshotFingerprint = snapshot.Fingerprint;
                    if (!changed)
                        continue;
                    PerfTrace.Mark("main.signal_rx", "fallback");
                    (MainWindow as MainWindow)?.RefreshBatches();
                }
                else
                {
                    timeoutTicks = 0;
                    PerfTrace.Mark("main.signal_rx", SignalNames[signalled]);
                    // Import progress and prefetch hints touch no window — the
                    // resident process is expected to be hidden while they run.
                    if (signalled == 3)
                    {
                        _model?.RefreshImportProgress();
                        continue;
                    }
                    if (signalled == 2)
                    {
                        _model?.ConsumePrefetchHint();
                        continue;
                    }
                    if (MainWindow is not MainWindow window)
                        continue;
                    window.RefreshBatches();
                    // Only an explicit second launch pulls the window forward —
                    // the share helper's inbox signal just refreshes the list.
                    if (signalled == 1)
                    {
                        window.BringToFront();
                        CompatLayerStatus.PromptCleanupIfLeftover(window);
                    }
                }
                // The reload just wrote state.json; this is the new "nothing pending".
                lastSnapshotFingerprint = (await Task.Run(watcherReader.CapturePendingSnapshot, cancellationToken)).Fingerprint;
            }
            catch (OperationCanceledException) { return; }
            catch (Exception error)
            {
                InboxLogger.Write(paths, L10n.Text("监听 Inbox 失败"), error);
                try { await Task.Delay(1000, cancellationToken); }
                catch (OperationCanceledException) { return; }
            }
        }
    }

    private static void SignalExistingInstance()
    {
        try
        {
            using var signal = EventWaitHandle.OpenExisting(ForegroundEventName);
            signal.Set();
        }
        catch (WaitHandleCannotBeOpenedException) { }
    }

    private async Task RunPickerPreviewAsync(InboxPaths paths)
    {
        try
        {
            var demo = new List<EntryPickerOption>
            {
                new(ShareAction.Codex, null, "激活 ChatGPT 并直接粘贴到输入框。"),
                new(ShareAction.Claude, null, "激活 Claude 并直接粘贴到输入框。"),
                new(ShareAction.Doubao, null, "激活豆包，把压缩包路径粘贴到输入框。"),
                new(ShareAction.Obsidian, null, "知识库：Notes"),
                new(ShareAction.Clipboard, null, "只复制，不自动粘贴"),
                new(ShareAction.Custom, new ForwardTarget("com.example.work", "工作台", DateTimeOffset.UtcNow), "com.example.work"),
            };
            var window = new EntryPickerWindow(demo)
            {
                ContextLine = "聊天记录_产品讨论组.zip · 203 KB",
            };
            var answer = await window.ShowAndAwait();
            InboxLogger.Write(paths,
                $"picker-preview: kind={answer.Kind} action={answer.Action?.RawValue() ?? "null"} target={answer.Target?.DisplayName ?? "null"}");
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "picker-preview 运行失败。", error);
        }
        finally
        {
            Shutdown();
        }
    }

    private static string? ReadArgument(string[] args, string name)
    {
        for (var index = 0; index + 1 < args.Length; index++)
            if (string.Equals(args[index], name, StringComparison.OrdinalIgnoreCase))
                return args[index + 1];
        return null;
    }
}
