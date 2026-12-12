using System.Diagnostics;
using System.IO;
using System.Text.Json;
using WeChatBridge.Windows.Core;
using Windows.ApplicationModel;
using Windows.ApplicationModel.Activation;
using Windows.ApplicationModel.DataTransfer;
using Windows.ApplicationModel.DataTransfer.ShareTarget;
using Windows.Storage;

namespace WeChatBridge.ShareTarget;

/// <summary>
/// The fast path for share activations once a keeper process is resident.
/// Windows still launches a fresh helper for every share — that cannot be
/// avoided without WindowsAppSDK — but the stub it launches never loads WPF:
/// it brokers the ShareOperation (ReportStarted/DataRetrieved/Completed)
/// while the warm keeper shows the picker and commits the batch.
/// </summary>
internal static class StubForwarder
{
    public static readonly JsonSerializerOptions JsonOptions = SharePipeTransport.JsonOptions;

    /// <summary>
    /// Returns true when this activation was fully brokered through the
    /// keeper (or rejected with a user-visible failure) and the stub may exit;
    /// false when there is no keeper (or it could not be reached) and this
    /// process must handle the activation locally.
    /// </summary>
    public static bool TryForward(InboxPaths paths)
    {
        IActivatedEventArgs? activated;
        try
        {
            activated = AppInstance.GetActivatedEventArgs();
        }
        catch (Exception error)
        {
            InboxLogger.Write(paths, "读取激活参数失败。", error);
            return false;
        }

        if (activated is not { Kind: ActivationKind.ShareTarget }
            || activated is not IShareTargetActivatedEventArgs shareArgs)
            return false;

        var operation = shareArgs.ShareOperation;
        var resolvedAction = Program.TryResolvePackagedEntryAction(paths);
        var effectiveAction = resolvedAction ?? ShareAction.Hub;

        // Report before probing the pipe so WeChat's progress affordance is
        // live even while the keeper lookup is in flight.
        ShareReports.Started(operation);
        Trace(paths, "stub.args");

        var abort = ValidateAndCollect(operation, out var items);
        if (abort is not null)
        {
            Program.ReportShareFailure(paths, effectiveAction, abort, null);
            ShareReports.Failed(operation, abort);
            return true;
        }

        ShareReports.DataRetrieved(operation);
        Trace(paths, $"stub.items count={items.Count}");

        var payload = new ShareIpcPayload(items, null, resolvedAction?.RawValue());
        var result = SharePipeTransport.SendAsync(Program.PipeName, payload).GetAwaiter().GetResult();
        Trace(paths, $"stub.pipe-result status={result.Status} ok={result.Reply?.Ok}");

        switch (result.Status)
        {
            case SharePipeSendStatus.Replied when result.Reply is { Ok: true }:
                ShareReports.Completed(operation);
                InboxLogger.Write(paths, "已转交常驻 keeper 处理。");
                return true;

            case SharePipeSendStatus.Replied:
                var keeperError = result.Reply?.Error ?? "常驻分享服务未确认本次转发。";
                InboxLogger.Write(paths, $"keeper 返回失败：{keeperError}");
                ShareReports.Failed(operation, keeperError);
                return true;

            case SharePipeSendStatus.NotListening:
                // No keeper listening — this process becomes the keeper and handles locally.
                return false;

            case SharePipeSendStatus.AccessDenied:
                // Likely an elevated/UIPI mismatch with an existing keeper: do NOT try to kill it;
                // fall back cleanly to local handling so the share still completes.
                InboxLogger.Write(paths, "连接常驻 keeper 管道被拒绝（可能存在管理员权限隔离），改为本进程处理。", result.Error);
                return false;

            case SharePipeSendStatus.ReplyTimedOut:
                // Keeper already received the payload and may still be showing a picker or
                // draining a prior queued share — killing it would destroy an active share.
                var timeoutMessage = "转发等待超时，请检查是否有未关闭的微信流选择弹窗，或在微信流记录中重试。";
                Program.ReportShareFailure(paths, effectiveAction, timeoutMessage, result.Error);
                ShareReports.Failed(operation, timeoutMessage);
                return true;

            default:
                // Keeper died or disconnected mid-handoff. Clear stale helpers so this process
                // can take over and complete the ShareOperation locally.
                InboxLogger.Write(paths, $"keeper 转发失败（{result.Status}），改为本进程处理。", result.Error);
                KillOtherHelpers();
                return false;
        }
    }

    /// <summary>
    /// The stub-side copy of the share's validation: only files WeChat
    /// actually placed get a path worth forwarding.
    /// </summary>
    private static string? ValidateAndCollect(
        ShareOperation operation, out List<ShareIpcItem> items)
    {
        items = new List<ShareIpcItem>();
        if (!operation.Data.Contains(StandardDataFormats.StorageItems))
            return DescribeUnsupportedFormats(operation.Data);

        var storageItems = operation.Data.GetStorageItemsAsync()
            .AsTask().GetAwaiter().GetResult();
        if (storageItems.Count == 0)
            return "微信未提供可读取的转发文件，请重新选择聊天记录后转发。";

        foreach (var item in storageItems)
        {
            if (item is not StorageFile file)
                return "转发内容包含非文件项，请使用微信「合并转发」生成聊天记录压缩包后再转发。";
            if (string.IsNullOrWhiteSpace(file.Path))
                return $"无法读取转发文件路径：{file.Name}";
            items.Add(new ShareIpcItem(file.Path, file.Name, file.ContentType));
        }
        return null;
    }

    /// <summary>Builds a clear user-facing explanation when WeChat shares a non-file DataPackage.</summary>
    internal static string DescribeUnsupportedFormats(DataPackageView data)
    {
        try
        {
            var formats = data.AvailableFormats?.Where(f => !string.IsNullOrWhiteSpace(f)).Take(4).ToArray();
            if (formats is { Length: > 0 })
                return $"当前转发内容不包含文件（收到格式：{string.Join("、", formats)}），请在微信中使用「合并转发」生成聊天记录后再转发给微信流。";
        }
        catch
        {
        }
        return "当前转发内容不包含文件，请在微信中使用「合并转发」生成聊天记录后再转发给微信流。";
    }

    /// <summary>
    /// ShareOperation reports are advisory and single-shot: a stub that fell
    /// back to local handling has already issued some of them, and the second
    /// call throws <see cref="InvalidOperationException"/>. Every report goes
    /// through here so a duplicate can never kill the share.
    /// </summary>
    internal static class ShareReports
    {
        public static void Started(ShareOperation operation) =>
            Try(operation.ReportStarted);

        public static void DataRetrieved(ShareOperation operation) =>
            Try(operation.ReportDataRetrieved);

        public static void Completed(ShareOperation operation) =>
            Try(operation.ReportCompleted);

        public static void Failed(ShareOperation operation, string? message) =>
            Try(() => operation.ReportError(message ?? "分享处理失败。"));

        private static void Try(Action report)
        {
            try { report(); } catch { }
        }
    }

    /// <summary>Stage-boundary marks in windows.log, same series as the keeper's.</summary>
    private static void Trace(InboxPaths paths, string stage) =>
        InboxLogger.Write(paths, $"[trace] {stage}");

    /// <summary>
    /// Keeper replacement after a mid-share wedge: sweep every other helper so
    /// the pipe name frees for the process that takes over. Only processes
    /// running this same binary from this same directory count — a same-named
    /// dev or older copy elsewhere is left alone.
    /// </summary>
    private static void KillOtherHelpers()
    {
        try
        {
            var ownPath = Environment.ProcessPath;
            var ownDir = ownPath is null ? null : Path.GetDirectoryName(ownPath);
            foreach (var other in Process.GetProcessesByName(
                         Path.GetFileNameWithoutExtension(Environment.ProcessPath)))
            {
                using (other)
                {
                    if (other.Id == Environment.ProcessId)
                        continue;
                    string? otherDir = null;
                    try { otherDir = other.MainModule is { } module ? Path.GetDirectoryName(module.FileName) : null; }
                    catch { }
                    if (otherDir is null || ownDir is null
                        || !string.Equals(otherDir, ownDir, StringComparison.OrdinalIgnoreCase))
                        continue;
                    try { other.Kill(); } catch { }
                }
            }
        }
        catch { }
    }
}
