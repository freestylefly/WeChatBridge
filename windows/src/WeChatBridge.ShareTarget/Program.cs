using Microsoft.Win32;
using System.Collections.Specialized;
using System.Diagnostics;
using System.IO;
using System.IO.Pipes;
using System.Runtime.ExceptionServices;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Threading;
using System.Windows;
using System.Windows.Threading;
using WeChatBridge.Windows;
using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Services;
using Windows.ApplicationModel;
using Windows.ApplicationModel.Activation;
using Windows.ApplicationModel.DataTransfer;
using Windows.ApplicationModel.DataTransfer.ShareTarget;
using Windows.Storage;
using WpfClipboard = System.Windows.Clipboard;

namespace WeChatBridge.ShareTarget;

internal static class Program
{
    private const string ChangeEventName = "Local\\WeChatBridge.Windows.InboxChanged";

    /// <summary>The main app's single-instance mutex — probing it tells us whether a launch is needed at all.</summary>
    private const string MainMutexName = "Local\\WeChatBridge.Windows.Main";

    /// <summary>The named pipe a stub uses to hand a share to the resident keeper.</summary>
    internal const string PipeName = "WeChatBridge.ShareTarget.Pipe";

    /// <summary>One keeper per session — doubles as the residency election when two cold starts race.</summary>
    private const string KeeperMutexName = "Local\\WeChatBridge.ShareTarget.Keeper";

    /// <summary>Serialises share handling in the keeper: two shares in quick succession must not open two pickers or race the clipboard.</summary>
    private static readonly SemaphoreSlim ActivationGate = new(1, 1);

    /// <summary>Held for the process lifetime — releasing it would let a second cold start become a competing keeper.</summary>
    private static Mutex? _keeperMutex;

    /// <summary>Set by <see cref="KeeperMainAsync"/> when this process wins the keeper election.</summary>
    private static volatile bool _resident;

    /// <summary>
    /// Process roles. Only the first helper pays the cold start: it becomes
    /// the keeper and stays resident, WPF already warm. Every later share
    /// activation launches a stub that forwards the file list over
    /// <see cref="PipeName"/>, brokers the ShareOperation reports, and exits —
    /// the picker then comes from a process that is already running.
    /// (The inbox <c>AppInstance.RedirectActivationTo</c> has no desktop-side
    /// delivery mechanism — that redirect event exists only in WindowsAppSDK's
    /// AppLifecycle, which the sparse package cannot load — so the keeper is
    /// reached over a named pipe instead.)
    /// </summary>
    [STAThread]
    private static void Main(string[] args)
    {
        // Installer probe must not create an inbox, launch the keeper or open a picker.
        if (args.Contains("--registration-check", StringComparer.Ordinal))
        {
            Environment.Exit(ShareIdentityCheck.Run());
            return;
        }
        var paths = new InboxPaths();

        // Dev/self-test hook: `WeChatBridge.ShareTarget.exe --picker-preview`
        // opens the entry panel with sample rows so the design can be
        // exercised without a real WeChat share. Checked first so a preview
        // never forwards to a resident keeper.
        if (args.Contains("--picker-preview", StringComparer.Ordinal))
        {
            RunMessageLoop(() => PreviewEntryPicker());
            return;
        }

        if (StubForwarder.TryForward(paths))
            return;

        // No keeper answered: become it — handle this activation, then stay
        // resident serving the stubs that follow.
        RunMessageLoop(() => KeeperMainAsync(paths));
    }

    /// <summary>
    /// The WPF dispatcher as a main loop: <paramref name="run"/> executes on
    /// the STA thread and its continuations land back here. A process that won
    /// the keeper election never shuts the loop down — it keeps pumping so
    /// piped shares can surface the picker without another cold start.
    /// </summary>
    private static void RunMessageLoop(Func<Task> run)
    {
        SynchronizationContext.SetSynchronizationContext(new DispatcherSynchronizationContext());
        var task = run();
        task.ContinueWith(t =>
        {
            _ = t.Exception; // observed; every branch already logs its own failure
            if (!_resident)
                Dispatcher.CurrentDispatcher.BeginInvokeShutdown(DispatcherPriority.Background);
        });
        Dispatcher.Run();
    }

    /// <summary>
    /// The keeper role: win the election, open the stub pipe, then handle the
    /// activation this process was itself launched for. A process that lost a
    /// double cold-start race still handles its own activation — it just does
    /// not become resident.
    /// </summary>
    private static async Task KeeperMainAsync(InboxPaths paths)
    {
        var isKeeper = false;
        try
        {
            _keeperMutex = new Mutex(true, KeeperMutexName, out isKeeper);
        }
        catch (Exception error)
        {
            // E.g. UnauthorizedAccessException when an elevated keeper holds the mutex:
            // never crash before handling this activation — proceed in one-shot mode.
            InboxLogger.Write(paths, "无法获取常驻 keeper 互斥体，将以单次模式处理本次分享。", error);
            _keeperMutex = null;
            isKeeper = false;
        }

        if (isKeeper)
        {
            _resident = true;
            _ = ServeStubsAsync(paths);
        }
        else
        {
            _keeperMutex?.Dispose();
            _keeperMutex = null;
        }

        // Unpackaged/debug/compat-warmup runs have no activation payload — a throw
        // here must not fault the keeper task before the dispatcher even settles.
        IActivatedEventArgs? activated = null;
        try
        {
            activated = AppInstance.GetActivatedEventArgs();
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "读取激活参数失败。", error);
        }
        await HandleActivationAsync(paths, activated);

        // Warm XAML/JSON/JIT after the activation settles, so the first piped
        // share runs on hot paths — residency is worthless if the warm-up
        // still lands inside someone's share.
        if (_resident)
            _ = WarmKeeperAsync(paths);
    }

    /// <summary>
    /// The accept loop: each connection is immediately handed off to a worker
    /// so the next <see cref="NamedPipeServerStream"/> begins listening with no
    /// unmonitored gap during client identity checks or payload reads.
    /// </summary>
    private static async Task ServeStubsAsync(InboxPaths paths)
    {
        var ui = Dispatcher.CurrentDispatcher;
        while (true)
        {
            try
            {
                var pipe = new NamedPipeServerStream(
                    PipeName, PipeDirection.InOut,
                    NamedPipeServerStream.MaxAllowedServerInstances,
                    PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
                await pipe.WaitForConnectionAsync();
                _ = Task.Run(() => HandleIncomingPipeAsync(paths, ui, pipe));
            }
            catch (UnauthorizedAccessException error)
            {
                InboxLogger.Write(paths, "无法创建常驻分享管道（可能被更高权限实例占用），停止管道监听。", error);
                return;
            }
            catch (Exception error)
            {
                InboxLogger.Write(paths, "stub 通道异常", error);
                await Task.Delay(250); // don't hot-loop on a broken pipe
            }
        }
    }

    private static async Task HandleIncomingPipeAsync(InboxPaths paths, Dispatcher ui, NamedPipeServerStream pipe)
    {
        using (pipe)
        {
            if (!IsOwnClient(pipe, paths))
            {
                try
                {
                    await SharePipeTransport.WriteReplyAsync(
                        pipe, new ShareIpcReply(false, "管道客户端身份校验未通过。"));
                }
                catch { }
                return;
            }

            Trace(paths, "keeper.pipe-accepted");
            ShareIpcPayload? payload;
            try
            {
                var line = await BoundedLineReader.ReadAsync(pipe);
                payload = line is null ? null
                    : JsonSerializer.Deserialize<ShareIpcPayload>(line, StubForwarder.JsonOptions);
            }
            catch (Exception error)
            {
                var message = $"读取转发请求失败：{error.Message}";
                ReportShareFailure(paths, ShareAction.Hub, message, error);
                try { await SharePipeTransport.WriteReplyAsync(pipe, new ShareIpcReply(false, message)); } catch { }
                return;
            }

            try
            {
                await ui.InvokeAsync(() => HandleStubShareAsync(paths, pipe, payload)).Task.Unwrap();
            }
            catch (Exception error)
            {
                var message = $"调度转发处理失败：{error.Message}";
                ReportShareFailure(paths, ShareAction.Hub, message, error);
                try { await SharePipeTransport.WriteReplyAsync(pipe, new ShareIpcReply(false, message)); } catch { }
            }
        }
    }

    /// <summary>
    /// Only this binary's own stub processes may drive the keeper. The pipe is
    /// reachable by any same-user process (remote clients surface with an
    /// unusable client pid and are refused by the same check), so an
    /// unauthenticated peer could otherwise inject shares or hold the
    /// serialisation gate open. A stub is literally the same binary, so the
    /// check compares the client process's image path against our own.
    ///
    /// The compat layer is the second legitimate client: the shim inside
    /// WeChat's shareSender.exe speaks the same protocol, and its host image
    /// is shareSender.exe, not ours. It is recognised by the
    /// TransferTargetShim.dll module it has loaded from the system install
    /// dir — loading that DLL is what proves the caller is the compat layer.
    /// </summary>
    private static bool IsOwnClient(NamedPipeServerStream pipe, InboxPaths paths)
    {
        try
        {
            if (!GetNamedPipeClientProcessId(pipe.SafePipeHandle, out var clientPid) || clientPid == 0)
                return false;
            using var client = Process.GetProcessById((int)clientPid);
            var exe = client.MainModule?.FileName;
            var own = Environment.ProcessPath;
            var allowed = exe is not null && own is not null
                && string.Equals(Path.GetFullPath(exe), Path.GetFullPath(own), StringComparison.OrdinalIgnoreCase);
            if (!allowed)
                allowed = ClientHostsCompatShim(client, paths);
            if (!allowed)
                InboxLogger.Write(paths, $"已拒绝非本体管道客户端：pid={clientPid} exe={exe}");
            return allowed;
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "管道客户端校验失败，拒绝连接。", error);
            return false;
        }
    }

    /// <summary>
    /// Image names the compat layer is ever hosted by — the two processes the
    /// IFEO hook launches (WeiLaunch injects the shim via the share panel's
    /// own activation path). Anything else that happens to have the DLL
    /// loaded is not a legitimate client: the module check proves "our code
    /// runs there", the image whitelist proves "it should be running there".
    /// </summary>
    private static readonly HashSet<string> ShimHostImages = new(StringComparer.OrdinalIgnoreCase)
    {
        "shareSender.exe",
        "Weixin.exe",
    };

    /// <summary>
    /// True when the client process has the compat-layer shim loaded from an
    /// administrator-protected install dir (Program Files) AND its image is a
    /// process WeChat actually runs the share path through. Module
    /// enumeration needs only same-user read access; on failure the safe
    /// answer is false and the shim falls back to a direct Inbox write.
    /// </summary>
    private static bool ClientHostsCompatShim(Process client, InboxPaths paths)
    {
        try
        {
            var exeName = Path.GetFileName(client.MainModule?.FileName);
            if (exeName is null || !ShimHostImages.Contains(exeName))
                return false;
            var trustedRoots = new[]
            {
                Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),
                Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86),
                AppContext.BaseDirectory,
                new DirectoryInfo(AppContext.BaseDirectory).Parent?.FullName,
            }
            .Where(r => !string.IsNullOrWhiteSpace(r))
            .Select(r => Path.GetFullPath(r!).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar) + Path.DirectorySeparatorChar)
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToArray();

            foreach (ProcessModule module in client.Modules)
            {
                var name = module.FileName;
                if (name is null
                    || !string.Equals(Path.GetFileName(name), "TransferTargetShim.dll", StringComparison.OrdinalIgnoreCase))
                    continue;
                var full = Path.GetFullPath(name);
                if (trustedRoots.Any(root => full.StartsWith(root, StringComparison.OrdinalIgnoreCase)))
                    return true;
            }
            return false;
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "管道客户端模块枚举失败。", error);
            return false;
        }
    }

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetNamedPipeClientProcessId(SafeHandle handle, out uint clientProcessId);

    /// <summary>
    /// One piped share, handled inside the keeper on the STA dispatcher.
    /// Payload reading and client authentication already completed off-UI.
    /// </summary>
    private static async Task HandleStubShareAsync(InboxPaths paths, Stream pipe, ShareIpcPayload? payload)
    {
        var action = ResolvePipedEntryAction(paths, payload);
        try
        {
            await ActivationGate.WaitAsync();
            try
            {
                if (payload is null || payload.Abort is not null || payload.Items is not { Count: > 0 })
                {
                    var reason = payload?.Abort ?? "收到的转发负载为空，未包含有效文件。";
                    ReportShareFailure(paths, action, reason, null);
                    await SharePipeTransport.WriteReplyAsync(pipe, new ShareIpcReply(false, reason));
                    return;
                }

                var (entryPick, picker) = action == ShareAction.Hub
                    ? AskShareEntry(paths)
                    : (Task.FromResult<EntryPickerAnswer?>(null), null);
                if (picker is not null)
                    Trace(paths, "share.picker-up");

                try
                {
                    var sources = payload.Items.Select((item, index) =>
                        new InboxSourceFile(item.Path, item.Name, item.ContentType, index, 0)).ToList();

                    await ProcessShareAsync(paths, sources, action, entryPick, picker);
                    await SharePipeTransport.WriteReplyAsync(pipe, new ShareIpcReply(true, null));
                }
                catch (Exception error)
                {
                    picker?.Close();
                    ReportShareFailure(paths, action, error.Message, error);
                    await SharePipeTransport.WriteReplyAsync(pipe, new ShareIpcReply(false, error.Message));
                }
            }
            finally
            {
                ActivationGate.Release();
            }
        }
        catch (Exception error)
        {
            ReportShareFailure(paths, action, error.Message, error);
            try
            {
                await SharePipeTransport.WriteReplyAsync(pipe, new ShareIpcReply(false, error.Message));
            }
            catch { }
        }
    }

    /// <summary>
    /// One share activation — the keeper's own, launched by Windows directly.
    /// Runs entirely on the dispatcher thread, gated so a piped share cannot
    /// interleave with a picker that is already open.
    /// </summary>
    private static async Task HandleActivationAsync(InboxPaths paths, IActivatedEventArgs? activated)
    {
        await ActivationGate.WaitAsync();
        try
        {
            if (activated is null || activated.Kind == ActivationKind.Launch)
            {
                // Normal for compat-layer ShellExecuteW warm-up or unpackaged dev runs.
                InboxLogger.Write(paths, $"无 Share Target 负载（kind={activated?.Kind.ToString() ?? "null"}），保持常驻等待管道请求。");
                return;
            }

            if (activated.Kind != ActivationKind.ShareTarget)
            {
                InboxLogger.Write(paths, $"收到非分享激活：{activated.Kind}");
                return;
            }

            // For share activation the args object itself implements
            // IShareTargetActivatedEventArgs.
            if (activated is not IShareTargetActivatedEventArgs shareArgs)
            {
                var message = $"Share Target 激活参数类型不匹配：{activated.GetType().FullName}";
                ReportShareFailure(paths, ShareAction.Hub, message, null);
                return;
            }

            var operation = shareArgs.ShareOperation;
            // Reports tolerate duplicates: a stub that fell back to local
            // handling already issued Started/DataRetrieved on this operation.
            StubForwarder.ShareReports.Started(operation);
            var action = TryResolvePackagedEntryAction(paths) ?? ShareAction.Hub;
            EntryPickerWindow? picker = null;

            try
            {
                if (!operation.Data.Contains(StandardDataFormats.StorageItems))
                    throw new InboxValidationException(StubForwarder.DescribeUnsupportedFormats(operation.Data));
                var sources = await SourcesAsync(operation);
                StubForwarder.ShareReports.DataRetrieved(operation);

                var (entryPick, createdPicker) = action == ShareAction.Hub
                    ? AskShareEntry(paths)
                    : (Task.FromResult<EntryPickerAnswer?>(null), null);
                picker = createdPicker;
                if (picker is not null)
                    Trace(paths, "share.picker-up");

                await ProcessShareAsync(paths, sources, action, entryPick, picker);
                StubForwarder.ShareReports.Completed(operation);
            }
            catch (Exception error)
            {
                // A panel raised before the failure must not linger showing
                // its receiving strip until the deadline.
                picker?.Close();
                ReportShareFailure(paths, action, error.Message, error);
                StubForwarder.ShareReports.Failed(operation, error.Message);
            }
        }
        catch (Exception error)
        {
            ReportShareFailure(paths, ShareAction.Hub, $"分享激活初始化失败：{error.Message}", error);
        }
        finally
        {
            ActivationGate.Release();
        }
    }

    /// <summary>The share's file list, validated and flattened — the keeper-local counterpart of what a stub pipes over.</summary>
    private static async Task<List<InboxSourceFile>> SourcesAsync(ShareOperation operation)
    {
        var storageItems = await operation.Data.GetStorageItemsAsync().AsTask();
        if (storageItems.Count == 0)
            throw new InboxValidationException("分享中没有文件。");

        var sources = new List<InboxSourceFile>(storageItems.Count);
        for (var itemIndex = 0; itemIndex < storageItems.Count; itemIndex++)
        {
            if (storageItems[itemIndex] is not StorageFile file)
                throw new InboxValidationException("分享项不是可读取的文件。");
            if (string.IsNullOrWhiteSpace(file.Path))
                throw new InboxValidationException($"无法读取分享文件：{file.Name}");

            sources.Add(new InboxSourceFile(
                file.Path,
                file.Name,
                file.ContentType,
                itemIndex,
                0));
        }
        return sources;
    }

    /// <summary>
    /// The share's tail end, identical for both entry paths: context line,
    /// staging overlapped with the pick, atomic commit, clipboard, and the
    /// main process. ShareOperation reporting is the caller's — a stub does
    /// it for piped shares, this process for its own activation.
    /// </summary>
    private static async Task ProcessShareAsync(
        InboxPaths paths,
        IReadOnlyList<InboxSourceFile> sources,
        ShareAction action,
        Task<EntryPickerAnswer?>? entryPick,
        EntryPickerWindow? picker)
    {
        // What arrived, under the picker's title — known the moment the
        // file names are, while the user is still reading the rows.
        picker?.SetContext(ContextLine(sources));
        var titleSnapshot = WeChatBridge.Windows.Services.WeChatUiTitleReader.ReadWithFallbackAsync();
        Trace(paths, $"share.sources count={sources.Count}");

        // Staging overlaps the pick: whatever the user answers, the batch
        // commits — only the intent/outcome written on top of it differs.
        var stageTask = InboxWriter.StageAsync(
            paths, sources, cancellationToken: default, limits: null, action: action);
        CollectionImportSession? receipt = null;
        using var stopReceipt = new CancellationTokenSource();
        var receiptChoice = StartReceiptAsync();
        async Task StartReceiptAsync()
        {
            try
            {
                var choice = entryPick is null ? null : await entryPick.WaitAsync(stopReceipt.Token);
                var (resolved, _) = ResolveForward(action, choice);
                if (resolved?.Action != ShareAction.Collect) return;
                receipt = new CollectionImportSession(paths);
                try { EnsureMainProcessRunning(paths, Guid.Empty, throwOnFailure: false); }
                catch (Exception error) { InboxLogger.Write(paths, "保存进度唤醒主程序失败", error); }
            }
            catch (OperationCanceledException) { }
        }
        try
        {
            var staged = await stageTask;
            // Tell the resident app which batch is coming while the user is still
            // weighing the rows — its title read and ZIP parse then finish inside
            // the decision time instead of after the click.
            PrefetchHint.Publish(paths, staged);
            Trace(paths, $"share.staged batch={staged.BatchId:N}");
            var answer = entryPick is null ? null : await entryPick;
            Trace(paths, $"share.answer kind={answer?.Kind.ToString() ?? "none"}");

            await receiptChoice;
            var (intent, initialOutcome) = ResolveForward(action, answer);
            string? chatName = null;
            try { chatName = (await titleSnapshot.WaitAsync(TimeSpan.FromSeconds(3)))?.Name; } catch { }
            var committed = await InboxWriter.CommitAsync(
                paths, staged, intent, initialOutcome, chatName: chatName);
            Trace(paths, $"share.committed batch={committed.BatchId:N}");
            // The batch is durable at this point, so everything below is an
            // optimisation that is allowed to fail. Sweeping here is what keeps
            // debris from a share that was killed mid-copy from accumulating —
            // off the dispatcher so it cannot stall the next pick.
            _ = Task.Run(() => paths.PruneStaging());
            // The final picker choice owns the action; Hub may have selected Collect.
            var clipboardWritten = ShareActions.WritesClipboardOnReceipt(action, intent)
                && TryWriteClipboard(committed.Manifest.Items, committed.BatchDirectory, paths);
            Trace(paths, $"share.clipboard ok={clipboardWritten}");
            receipt?.Finish(true);
            SignalMainProcess(paths);
            EnsureMainProcessRunning(paths, committed.BatchId, throwOnFailure: true);
            InboxLogger.Write(paths, $"分享批次已提交：{committed.BatchId}; action={action.RawValue()}; intent={intent?.Action.RawValue() ?? "none"}; clipboard={clipboardWritten}");
        }
        finally
        {
            stopReceipt.Cancel();
            await receiptChoice;
            receipt?.Dispose();
        }
    }

    /// <summary>
    /// The header's payload line: what WeChat handed over, in one glance.
    /// </summary>
    private static string ContextLine(IReadOnlyList<InboxSourceFile> sources)
    {
        var bytes = sources.Sum(s =>
        {
            try { return new FileInfo(s.SourcePath).Length; }
            catch { return 0L; }
        });
        var size = ByteText.Format(bytes);
        return sources.Count == 1
            ? $"{sources[0].DisplayName} · {size}"
            : $"{sources[0].DisplayName} 等 {sources.Count} 个 · {size}";
    }

    /// <summary>
    /// The Hub question asked in this process. The window comes back alongside
    /// its answer task so the caller can still fill the payload line after the
    /// share's files are known. A picker that cannot be built falls back to
    /// "picked Hub": the intent then still says hub and the app asks its own
    /// picker, so a helper-side failure never loses the share's question.
    /// </summary>
    private static (Task<EntryPickerAnswer?> Answer, EntryPickerWindow? Window) AskShareEntry(InboxPaths paths)
    {
        try
        {
            var (settings, targets) = EntryConfig();
            var options = ShareEntryCatalog.BuildOptions(settings, targets);
            switch (options.Count)
            {
                // Nothing enabled: leave the hub intent; the app surfaces its
                // 还没有开启任何入口 toast rather than answering silently here.
                case 0:
                    return (Task.FromResult<EntryPickerAnswer?>(
                        EntryPickerAnswer.Picked(ShareAction.Hub, null)), null);
                case 1:
                    return (Task.FromResult<EntryPickerAnswer?>(
                        EntryPickerAnswer.Picked(options[0].Action, options[0].Target)), null);
                default:
                    var window = new EntryPickerWindow(options)
                    {
                        ContextLine = "正在接收文件…",
                        IsReceiving = true,
                    };
                    return (Await(window), window);

                    static async Task<EntryPickerAnswer?> Await(EntryPickerWindow picker) =>
                        await picker.ShowAndAwait();
            }
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "入口选择面板初始化失败，交给主程序询问。", error);
            return (Task.FromResult<EntryPickerAnswer?>(
                EntryPickerAnswer.Picked(ShareAction.Hub, null)), null);
        }
    }

    /// <summary>
    /// Settings and custom targets, cached by file write time: the keeper asks
    /// on every share, but the files only change when the user edits the 入口
    /// pane — a stat per file is the whole cost of staying correct.
    /// </summary>
    private static (AppSettings Settings, List<ForwardTarget> Targets) EntryConfig()
    {
        var settingsPath = Path.Combine(ConfigStore.DefaultDirectory, AppSettings.FileName);
        var targetsPath = Path.Combine(ConfigStore.DefaultDirectory, ForwardTargetStore.FileName);
        var writes = (WriteTime(settingsPath), WriteTime(targetsPath));
        if (_entryCache is { } cached && cached.Writes == writes)
            return (cached.Settings, cached.Targets);
        var settings = new AppSettingsStore().Load();
        var targets = new ForwardTargetStore().Load();
        _entryCache = (writes, settings, targets);
        return (settings, targets);

        static DateTime WriteTime(string path) =>
            File.Exists(path) ? File.GetLastWriteTimeUtc(path) : DateTime.MinValue;
    }

    private static ((DateTime Settings, DateTime Targets) Writes, AppSettings Settings, List<ForwardTarget> Targets)? _entryCache;

    /// <summary>Stage-boundary marks in windows.log — the only way to see where a share actually spent its time.</summary>
    private static void Trace(InboxPaths paths, string stage) =>
        InboxLogger.Write(paths, $"[trace] {stage}");

    /// <summary>
    /// Maps the entry pick — or the non-Hub share-menu entry — onto the
    /// intent/outcome pair committed with the batch. A picked entry writes its
    /// resolved intent so the app forwards without asking again; a cancelled
    /// or expired pick settles the batch right here, since the question was
    /// already answered with "nothing".
    /// </summary>
    private static (BatchIntent? Intent, BatchOutcome? InitialOutcome) ResolveForward(
        ShareAction action, EntryPickerAnswer? answer)
    {
        switch (answer?.Kind)
        {
            case EntryPickerAnswerKind.Picked:
                var picked = answer.Action ?? ShareAction.Hub;
                return (picked.NeedsIntent()
                    ? new BatchIntent
                    {
                        Action = picked,
                        RequestedAt = DateTimeOffset.UtcNow,
                        TargetBundleIdentifier = answer.Target?.BundleIdentifier,
                        TargetDisplayName = answer.Target?.DisplayName,
                    }
                    : null, null);
            case EntryPickerAnswerKind.Cancelled:
                return (null, new BatchOutcome(
                    BatchOutcomeKind.Failed, "已在转发面板取消", DateTimeOffset.UtcNow));
            case EntryPickerAnswerKind.Expired:
                return (null, new BatchOutcome(
                    BatchOutcomeKind.Expired, "转发面板超时未选择", DateTimeOffset.UtcNow));
            default:
                // Not the hub: the share-menu entry itself is the answer.
                return (action.NeedsIntent()
                    ? new BatchIntent { Action = action, RequestedAt = DateTimeOffset.UtcNow }
                    : null, null);
        }
    }

    /// <summary>
    /// Self-test: the entry panel over demo rows. Lets the redesign be previewed
    /// (`--picker-preview`) without standing up a real WeChat share.
    /// </summary>
    private static async Task PreviewEntryPicker()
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
        InboxLogger.Write(new InboxPaths(),
            $"picker-preview: kind={answer.Kind} action={answer.Action?.RawValue() ?? "null"} target={answer.Target?.DisplayName ?? "null"}");
    }

    /// <summary>
    /// Resolves which share-menu entry invoked this process from package AUMID.
    /// Returns null when running unpackaged (e.g. launched via ShellExecuteW by
    /// the compat layer) so callers default to <see cref="ShareAction.Hub"/>
    /// rather than silently degrading to Clipboard.
    /// </summary>
    internal static ShareAction? TryResolvePackagedEntryAction(InboxPaths paths)
    {
        try
        {
            var aumid = AppInfo.Current.AppUserModelId;
            InboxLogger.Write(paths, $"当前进程 AUMID：{aumid ?? "(null)"}");
            var appId = aumid?.Split('!').LastOrDefault();
            foreach (var action in ShareActions.All.Append(ShareAction.Hub))
            {
                if (string.Equals(appId, action.ShareEntryId(), StringComparison.Ordinal))
                    return action;
            }
            InboxLogger.Write(paths, $"未识别的分享入口 AUMID：{aumid}");
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "当前进程无打包身份（如兼容层拉起），将按默认入口微信流处理。", error);
        }
        return null;
    }

    private static ShareAction ResolvePipedEntryAction(InboxPaths paths, ShareIpcPayload? payload)
    {
        if (payload?.Action is { Length: > 0 } raw && ShareActions.FromRawValue(raw) is { } explicitAction)
            return explicitAction;
        return TryResolvePackagedEntryAction(paths) ?? ShareAction.Hub;
    }

    /// <summary>
    /// Persists a user-visible failure report to <c>Inbox\Failures\</c>, wakes the
    /// main app so it surfaces a tray balloon / toast immediately, and falls back
    /// to a local warning dialog if the main app cannot be reached at all.
    /// </summary>
    internal static void ReportShareFailure(InboxPaths paths, ShareAction action, string message, Exception? error)
    {
        var display = string.IsNullOrWhiteSpace(message) ? "分享处理失败，请重试。" : message;
        InboxLogger.Write(paths, $"[share-failure] action={action.RawValue()} message={display}", error);
        ShareFailure.Record(new ShareFailure(DateTimeOffset.UtcNow, action, display), paths);
        SignalMainProcess(paths);
        var hostReachable = EnsureMainProcessRunning(paths, Guid.Empty, throwOnFailure: false);
        if (!hostReachable)
        {
            try
            {
                MessageBox.Show(
                    $"微信流未能完成此次转发：\n{display}\n\n同时未能自动启动微信流主程序，请手动打开微信流查看记录或重新安装。",
                    "微信流",
                    MessageBoxButton.OK,
                    MessageBoxImage.Warning);
            }
            catch (Exception dialogError)
            {
                InboxLogger.Write(paths, "显示本地错误提示框失败。", dialogError);
            }
        }
    }

    private static bool TryWriteClipboard(
        IReadOnlyList<ManifestItem> items,
        string batchDirectory,
        InboxPaths paths)
    {
        try
        {
            var files = new StringCollection();
            foreach (var item in items)
            {
                // Manifest items are resolved inside the batch directory only —
                // same confinement as InboxReader, since the manifest on disk is
                // same-user writable (the compat shim writes this protocol too).
                var path = InboxReader.TryResolveItemPath(batchDirectory, item.RelativePath);
                if (path is null || !File.Exists(path))
                    throw new FileNotFoundException("批次文件不存在", item.RelativePath);
                files.Add(path);
            }

            Exception? clipboardError = null;
            if (Thread.CurrentThread.GetApartmentState() == ApartmentState.STA)
            {
                // The keeper's dispatcher thread is already STA — write in
                // place instead of paying a thread spawn per share.
                try
                {
                    WpfClipboard.SetFileDropList(files);
                }
                catch (Exception error)
                {
                    clipboardError = error;
                }
            }
            else
            {
                var clipboardThread = new Thread(() =>
                {
                    try
                    {
                        WpfClipboard.SetFileDropList(files);
                    }
                    catch (Exception error)
                    {
                        clipboardError = error;
                    }
                });
                clipboardThread.SetApartmentState(ApartmentState.STA);
                clipboardThread.Start();
                clipboardThread.Join();
            }

            if (clipboardError is not null)
                ExceptionDispatchInfo.Capture(clipboardError).Throw();

            return true;
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "写入 FileDropList 失败；批次已保留", error);
            return false;
        }
    }

    private static bool SignalMainProcess(InboxPaths paths)
    {
        try
        {
            using var signal = new EventWaitHandle(false, EventResetMode.AutoReset, ChangeEventName);
            return signal.Set();
        }
        catch (UnauthorizedAccessException error)
        {
            InboxLogger.Write(paths, "无法向主进程发送事件信号（权限不足，主进程可能以管理员运行），等待主进程目录轮询接管。", error);
            return false;
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "发送 InboxChanged 信号失败。", error);
            return false;
        }
    }

    private static string? ReadHkcuString(string subKey, string valueName)
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(subKey);
            return key?.GetValue(valueName) as string;
        }
        catch
        {
            return null;
        }
    }

    private enum MainMutexProbe
    {
        NotRunning,
        Running,
        ElevatedRunning,
    }

    private static MainMutexProbe ProbeMainMutex()
    {
        try
        {
            using var _ = Mutex.OpenExisting(MainMutexName);
            return MainMutexProbe.Running;
        }
        catch (WaitHandleCannotBeOpenedException)
        {
            return MainMutexProbe.NotRunning;
        }
        catch (UnauthorizedAccessException)
        {
            return MainMutexProbe.ElevatedRunning;
        }
        catch
        {
            return MainMutexProbe.NotRunning;
        }
    }

    private static bool EnsureMainProcessRunning(InboxPaths paths, Guid batchId, bool throwOnFailure)
    {
        var probe = ProbeMainMutex();
        if (probe == MainMutexProbe.Running)
        {
            Trace(paths, "share.main-resident skip-launch");
            SignalMainProcess(paths);
            return true;
        }
        if (probe == MainMutexProbe.ElevatedRunning)
        {
            InboxLogger.Write(paths, "检测到微信流主进程正以更高权限（管理员）运行，跳过重复拉起并依赖 Inbox 自动扫描接管。");
            SignalMainProcess(paths);
            return true;
        }

        var mainPath = MainProcessLocator.FindExecutable(
            AppContext.BaseDirectory,
            readHkcuString: ReadHkcuString);
        if (mainPath is null)
        {
            var message = "未找到微信流主程序（WeChatBridge.Windows.exe），请检查安装目录或重新安装。";
            InboxLogger.Write(paths, message);
            if (throwOnFailure)
                throw new FileNotFoundException(message, MainProcessLocator.MainExecutableName);
            return false;
        }

        var workingDir = Path.GetDirectoryName(mainPath) ?? AppContext.BaseDirectory;
        var args = batchId == Guid.Empty ? "--background" : $"--background --batch-id {batchId:D}";
        Process? started;
        try
        {
            started = Process.Start(new ProcessStartInfo
            {
                FileName = mainPath,
                Arguments = args,
                WorkingDirectory = workingDir,
                UseShellExecute = false,
            });
        }
        catch (Exception error)
        {
            var message = $"无法启动微信流主程序（{mainPath}）：{error.Message}";
            InboxLogger.Write(paths, message, error);
            if (throwOnFailure)
                throw new InvalidOperationException(message, error);
            return false;
        }

        if (started is null)
        {
            var message = $"未能拉起微信流主程序（{mainPath}）。";
            InboxLogger.Write(paths, message);
            if (throwOnFailure)
                throw new InvalidOperationException(message);
            return false;
        }

        using (started)
        {
            var deadline = Environment.TickCount64 + 3000;
            while (Environment.TickCount64 < deadline)
            {
                var current = ProbeMainMutex();
                if (current is MainMutexProbe.Running or MainMutexProbe.ElevatedRunning)
                {
                    Trace(paths, "share.main-launched ready");
                    SignalMainProcess(paths);
                    return true;
                }
                if (started.HasExited)
                {
                    // A clean 0 exit can happen if another instance won the mutex race; re-probe once.
                    var afterExit = ProbeMainMutex();
                    if (afterExit is MainMutexProbe.Running or MainMutexProbe.ElevatedRunning)
                    {
                        SignalMainProcess(paths);
                        return true;
                    }
                    var message = $"微信流主程序启动后异常退出（退出码 {started.ExitCode}），请手动打开微信流并在记录中重试。";
                    InboxLogger.Write(paths, message);
                    if (throwOnFailure)
                        throw new InvalidOperationException(message);
                    return false;
                }
                Thread.Sleep(100);
            }
        }

        // Still starting up after 3s — OnStartup drains Ready/Failures on first frame,
        // and we send one final signal in case its event handle just opened.
        Trace(paths, "share.main-launched pending");
        SignalMainProcess(paths);
        return true;
    }

    /// <summary>
    /// Post-activation warm-up for the keeper role: building one picker off
    /// camera pays the XAML parse and assembly loads, and the JSON runs prime
    /// the serializers — so the first piped share rides warm code paths.
    /// </summary>
    private static async Task WarmKeeperAsync(InboxPaths paths)
    {
        try
        {
            await Task.Delay(50); // let real share work keep dispatcher priority
            var probe = new List<EntryPickerOption>
            {
                new(ShareAction.Clipboard, null, "warm-up")
            };
            var window = new EntryPickerWindow(probe);
            window.Close();
            _ = JsonSerializer.Serialize(new ShareIpcReply(true, null), StubForwarder.JsonOptions);
            _ = JsonSerializer.Serialize(
                new BatchManifest(BatchManifest.CurrentSchemaVersion,
                    Guid.NewGuid(), DateTimeOffset.UtcNow, "warmup", []),
                BatchManifest.JsonOptions);
            Trace(paths, "keeper.warm done");
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "keeper 预热失败（不影响分享）", error);
        }
    }
}
