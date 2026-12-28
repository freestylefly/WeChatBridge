using System.Collections.Specialized;
using System.Diagnostics;
using System.IO;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Threading;
using System.Windows.Threading;
using WeChatBridge.Windows.Core;
using WpfClipboard = System.Windows.Clipboard;

namespace WeChatBridge.Windows.Services;

/// <summary>
/// Resident named-pipe server hosted inside <c>WeChatBridge.Windows.exe</c>.
/// Receives share payloads from the native C++ <c>WeChatBridge.ShareTarget.exe</c>
/// forwarder and <c>TransferTargetShim.dll</c>, replies with an immediate
/// <c>{"ok":true}</c> acknowledgement so the ShareTarget process can call
/// <c>ReportCompleted()</c> and dismiss WeChat's spinner at once, then presents
/// the prewarmed <see cref="EntryPickerWindow"/> and commits/dispatches the
/// batch directly in-process.
/// </summary>
public sealed class SharePipeServer : IDisposable
{
    public const string DefaultPipeName = SharePipeTransport.DefaultPipeName;
    public const string ShareTargetExecutableName = "WeChatBridge.ShareTarget.exe";
    /// <summary>Upper bound on waiting for WeChat's chat title snapshot before committing.</summary>
    public static readonly TimeSpan TitleWaitTimeout = TimeSpan.FromMilliseconds(50);
    private const string CompatShimModuleName = "TransferTargetShim.dll";

    private static readonly HashSet<string> ShimHostImages = new(StringComparer.OrdinalIgnoreCase)
    {
        "shareSender.exe",
        "Weixin.exe",
    };

    private readonly InboxPaths _paths;
    private readonly Dispatcher _dispatcher;
    private readonly Action _onRefreshBatches;
    private readonly Action<StagedShare>? _onPrefetchStaged;
    private readonly Action? _onRefreshImportProgress;
    private readonly string _pipeName;
    private readonly Func<NamedPipeServerStream, bool> _clientValidator;
    private readonly Func<Task<GroupTitleParser.Title?>> _titleReader;
    private readonly Func<IReadOnlyList<EntryPickerOption>, string?, (Task<EntryPickerAnswer?> Answer, EntryPickerWindow? Window)>? _entryPickerOverride;
    private readonly Func<IReadOnlyList<ManifestItem>, string, bool> _clipboardWriter;
    private readonly Func<(AppSettings Settings, List<ForwardTarget> Targets)> _entryConfigProvider;
    private readonly SemaphoreSlim _activationGate = new(1, 1);
    private readonly CancellationTokenSource _shutdown = new();

    private ((DateTime Settings, DateTime Targets) Writes, AppSettings Settings, List<ForwardTarget> Targets)? _entryCache;
    private Task? _acceptLoop;
    private int _disposed;

    public SharePipeServer(
        InboxPaths paths,
        Dispatcher dispatcher,
        Action onRefreshBatches,
        Action<StagedShare>? onPrefetchStaged = null,
        Action? onRefreshImportProgress = null,
        string pipeName = DefaultPipeName,
        Func<NamedPipeServerStream, bool>? clientValidator = null,
        Func<Task<GroupTitleParser.Title?>>? titleReader = null,
        Func<IReadOnlyList<EntryPickerOption>, string?, (Task<EntryPickerAnswer?> Answer, EntryPickerWindow? Window)>? entryPickerOverride = null,
        Func<IReadOnlyList<ManifestItem>, string, bool>? clipboardWriter = null,
        Func<(AppSettings Settings, List<ForwardTarget> Targets)>? entryConfigProvider = null)
    {
        _paths = paths;
        _dispatcher = dispatcher;
        _onRefreshBatches = onRefreshBatches;
        _onPrefetchStaged = onPrefetchStaged;
        _onRefreshImportProgress = onRefreshImportProgress;
        _pipeName = pipeName;
        _clientValidator = clientValidator ?? (pipe => IsOwnClient(pipe, _paths));
        _titleReader = titleReader ?? WeChatUiTitleReader.ReadWithFallbackAsync;
        _entryPickerOverride = entryPickerOverride;
        _clipboardWriter = clipboardWriter ?? ((items, batchDir) => TryWriteClipboard(items, batchDir, _paths));
        _entryConfigProvider = entryConfigProvider ?? EntryConfig;
    }

    /// <summary>Starts listening on the named pipe on a background task.</summary>
    public void Start()
    {
        if (_acceptLoop is not null || Volatile.Read(ref _disposed) != 0)
            return;
        _acceptLoop = Task.Run(() => ServeLoopAsync(_shutdown.Token));
    }

    /// <summary>Primes the IPC and manifest JSON serializers on idle.</summary>
    public static void WarmSerializers()
    {
        try
        {
            _ = JsonSerializer.Serialize(new ShareIpcReply(true, null), SharePipeTransport.JsonOptions);
            _ = JsonSerializer.Serialize(
                new BatchManifest(BatchManifest.CurrentSchemaVersion,
                    Guid.NewGuid(), DateTimeOffset.UtcNow, "warmup", []),
                BatchManifest.JsonOptions);
        }
        catch
        {
            // Warm-up only.
        }
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref _disposed, 1) != 0)
            return;
        try { _shutdown.Cancel(); } catch { }
        _shutdown.Dispose();
    }

    private async Task ServeLoopAsync(CancellationToken cancellationToken)
    {
        while (!cancellationToken.IsCancellationRequested)
        {
            NamedPipeServerStream? pipe = null;
            try
            {
                pipe = new NamedPipeServerStream(
                    _pipeName,
                    PipeDirection.InOut,
                    NamedPipeServerStream.MaxAllowedServerInstances,
                    PipeTransmissionMode.Byte,
                    PipeOptions.Asynchronous,
                    inBufferSize: 65536,
                    outBufferSize: 4096);
                await pipe.WaitForConnectionAsync(cancellationToken).ConfigureAwait(false);
                PerfTrace.Mark("main.pipe_accept");
                var connected = pipe;
                pipe = null;
                _ = Task.Run(() => HandleIncomingPipeAsync(connected, cancellationToken));
            }
            catch (OperationCanceledException)
            {
                pipe?.Dispose();
                return;
            }
            catch (UnauthorizedAccessException error)
            {
                pipe?.Dispose();
                InboxLogger.Write(_paths, "无法创建常驻分享管道（可能被更高权限实例占用），停止管道监听。", error);
                return;
            }
            catch (Exception error)
            {
                pipe?.Dispose();
                InboxLogger.Write(_paths, "分享管道监听异常", error);
                try { await Task.Delay(250, cancellationToken).ConfigureAwait(false); }
                catch (OperationCanceledException) { return; }
            }
        }
    }

    private async Task HandleIncomingPipeAsync(NamedPipeServerStream pipe, CancellationToken cancellationToken)
    {
        using (pipe)
        {
            if (!_clientValidator(pipe))
            {
                try
                {
                    await SharePipeTransport.WriteReplyAsync(
                        pipe, new ShareIpcReply(false, "管道客户端身份校验未通过。"), cancellationToken).ConfigureAwait(false);
                }
                catch { }
                return;
            }

            Trace("main.pipe-accepted");
            ShareIpcPayload? payload;
            try
            {
                var line = await BoundedLineReader.ReadAsync(pipe, cancellationToken: cancellationToken).ConfigureAwait(false);
                payload = line is null
                    ? null
                    : JsonSerializer.Deserialize<ShareIpcPayload>(line, SharePipeTransport.JsonOptions);
            }
            catch (Exception error)
            {
                var message = $"读取转发请求失败：{error.Message}";
                ReportShareFailure(ShareAction.Hub, message, error);
                try
                {
                    await SharePipeTransport.WriteReplyAsync(
                        pipe, new ShareIpcReply(false, message), cancellationToken).ConfigureAwait(false);
                }
                catch { }
                return;
            }
            PerfTrace.Mark("main.pipe_read");

            var action = ResolvePipedEntryAction(payload);
            var rejection = ValidatePayload(payload);
            if (rejection is not null)
            {
                ReportShareFailure(action, rejection, null);
                try
                {
                    await SharePipeTransport.WriteReplyAsync(
                        pipe, new ShareIpcReply(false, rejection), cancellationToken).ConfigureAwait(false);
                    PerfTrace.Mark("main.pipe_ack", "rejected");
                }
                catch { }
                return;
            }

            // Immediate ack (< 1 ms): lets the native ShareTarget forwarder call
            // ReportCompleted() and exit right away so WeChat's loading spinner
            // vanishes before the picker opens.
            try
            {
                await SharePipeTransport.WriteReplyAsync(
                    pipe, new ShareIpcReply(true, null), cancellationToken).ConfigureAwait(false);
                PerfTrace.Mark("main.pipe_ack", "ok");
            }
            catch (Exception error)
            {
                InboxLogger.Write(_paths, "回复分享管道确认失败（仍继续本地处理该分享）。", error);
            }

            var sources = payload!.Items!
                .Select((item, index) => new InboxSourceFile(item.Path, item.Name, item.ContentType, index, 0))
                .ToList();
            var contextLine = ContextLine(sources);
            // Started off-UI before entering the gate so WeChat's chat title is
            // captured while the conversation is still visible.
            var titleTask = StartTitleRead();
            _ = HandleAcceptedShareAsync(sources, contextLine, action, titleTask, cancellationToken);
        }
    }

    private async Task HandleAcceptedShareAsync(
        IReadOnlyList<InboxSourceFile> sources,
        string contextLine,
        ShareAction action,
        Task<GroupTitleParser.Title?> titleTask,
        CancellationToken cancellationToken)
    {
        try
        {
            await _activationGate.WaitAsync(cancellationToken).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            return;
        }

        try
        {
            await _dispatcher.InvokeAsync(() =>
                RunShareOnUiAsync(sources, contextLine, action, titleTask)).Task.Unwrap().ConfigureAwait(false);
        }
        catch (Exception error)
        {
            ReportShareFailure(action, $"调度转发处理失败：{error.Message}", error);
        }
        finally
        {
            _activationGate.Release();
        }
    }

    private async Task RunShareOnUiAsync(
        IReadOnlyList<InboxSourceFile> sources,
        string contextLine,
        ShareAction action,
        Task<GroupTitleParser.Title?> titleTask)
    {
        var (entryPick, picker) = action == ShareAction.Hub
            ? AskShareEntry(contextLine)
            : (Task.FromResult<EntryPickerAnswer?>(null), null);
        if (picker is not null)
            Trace("share.picker-up");

        try
        {
            await ProcessShareAsync(sources, action, entryPick, titleTask);
        }
        catch (Exception error)
        {
            picker?.Dismiss();
            ReportShareFailure(action, error.Message, error);
        }
    }

    private async Task ProcessShareAsync(
        IReadOnlyList<InboxSourceFile> sources,
        ShareAction action,
        Task<EntryPickerAnswer?>? entryPick,
        Task<GroupTitleParser.Title?> titleSnapshot)
    {
        Trace($"share.sources count={sources.Count}");

        // Staging overlaps the user's pick: whatever the user answers, the batch
        // commits — only the intent/outcome written on top of it differs.
        var stageTask = InboxWriter.StageAsync(
            _paths, sources, cancellationToken: default, limits: null, action: action);
        CollectionImportSession? receipt = null;
        using var stopReceipt = new CancellationTokenSource();
        var receiptChoice = StartReceiptAsync();

        async Task StartReceiptAsync()
        {
            try
            {
                var choice = entryPick is null ? null : await entryPick.WaitAsync(stopReceipt.Token);
                var (resolved, _) = ResolveForward(action, choice);
                if (resolved?.Action != ShareAction.Collect)
                    return;
                receipt = new CollectionImportSession(_paths);
                _onRefreshImportProgress?.Invoke();
            }
            catch (OperationCanceledException) { }
        }

        try
        {
            var staged = await stageTask;
            _onPrefetchStaged?.Invoke(staged);
            var batchId = staged.BatchId.ToString("N");
            Trace($"share.staged batch={batchId}");

            var answer = entryPick is null ? null : await entryPick;
            PerfTrace.Mark("main.picker_answer", batchId);
            Trace($"share.answer kind={answer?.Kind.ToString() ?? "none"}");

            await receiptChoice;
            var (intent, initialOutcome) = ResolveForward(action, answer);
            string? chatName = null;
            try { chatName = (await titleSnapshot.WaitAsync(TitleWaitTimeout))?.Name; } catch { }

            var committed = await InboxWriter.CommitAsync(
                _paths, staged, intent, initialOutcome, chatName: chatName);
            PerfTrace.Mark("main.committed", batchId);
            Trace($"share.committed batch={batchId}");

            _ = Task.Run(() => _paths.PruneStaging());

            var clipboardWritten = ShareActions.WritesClipboardOnReceipt(action, intent)
                && _clipboardWriter(committed.Manifest.Items, committed.BatchDirectory);
            Trace($"share.clipboard ok={clipboardWritten}");

            receipt?.Finish(true);
            _onRefreshImportProgress?.Invoke();
            // Same-process refresh: triggers MainWindow.RefreshBatches() -> MainViewModel.Reload()
            // directly without cross-process event signaling.
            _onRefreshBatches();
            InboxLogger.Write(_paths,
                $"分享批次已提交：{committed.BatchId}; action={action.RawValue()}; intent={intent?.Action.RawValue() ?? "none"}; clipboard={clipboardWritten}");
        }
        finally
        {
            stopReceipt.Cancel();
            await receiptChoice;
            receipt?.Dispose();
        }
    }

    private (Task<EntryPickerAnswer?> Answer, EntryPickerWindow? Window) AskShareEntry(string contextLine)
    {
        try
        {
            var (settings, targets) = _entryConfigProvider();
            var options = ShareEntryCatalog.BuildOptions(settings, targets);
            if (_entryPickerOverride is not null)
                return _entryPickerOverride(options, contextLine);

            switch (options.Count)
            {
                case 0:
                    return (Task.FromResult<EntryPickerAnswer?>(
                        EntryPickerAnswer.Picked(ShareAction.Hub, null)), null);
                case 1:
                    return (Task.FromResult<EntryPickerAnswer?>(
                        EntryPickerAnswer.Picked(options[0].Action, options[0].Target)), null);
                default:
                    var window = EntryPickerWindow.Acquire(options);
                    window.ContextLine = string.IsNullOrWhiteSpace(contextLine) ? null : contextLine;
                    window.IsReceiving = false;
                    return (Await(window), window);

                    static async Task<EntryPickerAnswer?> Await(EntryPickerWindow picker) =>
                        await picker.ShowAndAwait();
            }
        }
        catch (Exception error)
        {
            InboxLogger.Write(_paths, "入口选择面板初始化失败，交给主程序处理。", error);
            return (Task.FromResult<EntryPickerAnswer?>(
                EntryPickerAnswer.Picked(ShareAction.Hub, null)), null);
        }
    }

    private (AppSettings Settings, List<ForwardTarget> Targets) EntryConfig()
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

    private Task<GroupTitleParser.Title?> StartTitleRead() =>
        Task.Run(async () =>
        {
            try { return await _titleReader().ConfigureAwait(false); }
            catch { return null; }
        });

    private void ReportShareFailure(ShareAction action, string message, Exception? error)
    {
        var display = string.IsNullOrWhiteSpace(message) ? "分享处理失败，请重试。" : message;
        InboxLogger.Write(_paths, $"[share-failure] action={action.RawValue()} message={display}", error);
        ShareFailure.Record(new ShareFailure(DateTimeOffset.UtcNow, action, display), _paths);
        try
        {
            if (_dispatcher.CheckAccess())
                _onRefreshBatches();
            else
                _dispatcher.BeginInvoke(_onRefreshBatches);
        }
        catch (Exception dispatchError)
        {
            InboxLogger.Write(_paths, "通知主界面展示分享失败提示时异常。", dispatchError);
        }
    }

    private void Trace(string stage) =>
        InboxLogger.Write(_paths, $"[trace] {stage}");

    internal static string? ValidatePayload(ShareIpcPayload? payload)
    {
        if (payload is null)
            return "收到的转发负载为空，未包含有效文件。";
        if (!string.IsNullOrWhiteSpace(payload.Abort))
            return payload.Abort;
        if (payload.Items is { Count: > 0 })
            return null;

        var hasText = !string.IsNullOrWhiteSpace(payload.Text);
        var hasUri = !string.IsNullOrWhiteSpace(payload.Uri);
        if (hasText || hasUri)
        {
            var kind = hasUri && !hasText ? "链接" : "纯文本";
            return $"当前转发内容为{kind}，暂不支持直接转发纯文本或链接，请在微信中使用「合并转发」生成聊天记录后再转发给微信流。";
        }
        return "收到的转发负载为空，未包含有效文件。";
    }

    internal static ShareAction ResolvePipedEntryAction(ShareIpcPayload? payload)
    {
        if (payload?.Action is { Length: > 0 } raw && ShareActions.FromRawValue(raw) is { } explicitAction)
            return explicitAction;
        return ShareAction.Hub;
    }

    internal static (BatchIntent? Intent, BatchOutcome? InitialOutcome) ResolveForward(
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
                return (action.NeedsIntent()
                    ? new BatchIntent { Action = action, RequestedAt = DateTimeOffset.UtcNow }
                    : null, null);
        }
    }

    internal static string ContextLine(IReadOnlyList<InboxSourceFile> sources)
    {
        if (sources.Count == 0)
            return string.Empty;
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
                var path = InboxReader.TryResolveItemPath(batchDirectory, item.RelativePath);
                if (path is null || !File.Exists(path))
                    throw new FileNotFoundException("批次文件不存在", item.RelativePath);
                files.Add(path);
            }
            WpfClipboard.SetFileDropList(files);
            return true;
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "写入 FileDropList 失败；批次已保留", error);
            return false;
        }
    }

    /// <summary>
    /// Validates the connecting pipe client:
    /// 1) <c>WeChatBridge.ShareTarget.exe</c> located in the same install directory
    ///    (or any subdirectory beneath it); or
    /// 2) <c>shareSender.exe</c> / <c>Weixin.exe</c> hosting <c>TransferTargetShim.dll</c>
    ///    from a trusted install root.
    /// </summary>
    internal static bool IsOwnClient(NamedPipeServerStream pipe, InboxPaths paths)
    {
        try
        {
            if (!GetNamedPipeClientProcessId(pipe.SafePipeHandle, out var clientPid) || clientPid == 0)
                return false;
            using var client = Process.GetProcessById((int)clientPid);
            var exe = client.MainModule?.FileName;
            var own = Environment.ProcessPath;
            var allowed = IsAllowedClientExecutable(exe, own);
            if (!allowed)
                allowed = ClientHostsCompatShim(client, paths);
            if (!allowed)
                InboxLogger.Write(paths, $"已拒绝非受信任管道客户端：pid={clientPid} exe={exe}");
            return allowed;
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "管道客户端校验失败，拒绝连接。", error);
            return false;
        }
    }

    internal static bool IsAllowedClientExecutable(string? clientExePath, string? ownExePath)
    {
        if (string.IsNullOrWhiteSpace(clientExePath) || string.IsNullOrWhiteSpace(ownExePath))
            return false;
        try
        {
            var clientFull = Path.GetFullPath(clientExePath);
            var clientName = Path.GetFileName(clientFull);
            if (!string.Equals(clientName, ShareTargetExecutableName, StringComparison.OrdinalIgnoreCase))
                return false;

            var ownDir = Path.GetDirectoryName(Path.GetFullPath(ownExePath));
            if (string.IsNullOrWhiteSpace(ownDir))
                return false;
            var rootPrefix = ownDir.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
                + Path.DirectorySeparatorChar;
            return clientFull.StartsWith(rootPrefix, StringComparison.OrdinalIgnoreCase);
        }
        catch
        {
            return false;
        }
    }

    private static bool ClientHostsCompatShim(Process client, InboxPaths paths)
    {
        try
        {
            var exeName = Path.GetFileName(client.MainModule?.FileName);
            var trustedRoots = new[]
            {
                Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),
                Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86),
                AppContext.BaseDirectory,
                new DirectoryInfo(AppContext.BaseDirectory).Parent?.FullName,
            };
            var modulePaths = new List<string?>();
            foreach (ProcessModule module in client.Modules)
                modulePaths.Add(module.FileName);
            return IsAllowedCompatShimModule(exeName, modulePaths, trustedRoots);
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "管道客户端模块枚举失败。", error);
            return false;
        }
    }

    internal static bool IsAllowedCompatShimModule(
        string? clientExeName,
        IEnumerable<string?> modulePaths,
        IEnumerable<string?> trustedRoots)
    {
        if (string.IsNullOrWhiteSpace(clientExeName) || !ShimHostImages.Contains(clientExeName))
            return false;

        var normalizedRoots = trustedRoots
            .Where(r => !string.IsNullOrWhiteSpace(r))
            .Select(r => Path.GetFullPath(r!).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
                + Path.DirectorySeparatorChar)
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToArray();
        if (normalizedRoots.Length == 0)
            return false;

        foreach (var modulePath in modulePaths)
        {
            if (string.IsNullOrWhiteSpace(modulePath))
                continue;
            if (!string.Equals(Path.GetFileName(modulePath), CompatShimModuleName, StringComparison.OrdinalIgnoreCase))
                continue;
            try
            {
                var full = Path.GetFullPath(modulePath);
                if (normalizedRoots.Any(root => full.StartsWith(root, StringComparison.OrdinalIgnoreCase)))
                    return true;
            }
            catch
            {
                // Ignore malformed paths.
            }
        }
        return false;
    }

    [DllImport("kernel32.dll", SetLastError = true)]
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    private static extern bool GetNamedPipeClientProcessId(SafeHandle handle, out uint clientProcessId);
}
