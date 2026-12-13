using System.Globalization;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.Json.Serialization.Metadata;

namespace WeChatBridge.Windows.Core;

public sealed record InboxSourceFile(
    string SourcePath,
    string DisplayName,
    string? ContentType,
    int ItemIndex,
    int AttachmentIndex);

public sealed record ManifestItem(
    Guid Id,
    string DisplayName,
    string RelativePath,
    string? ContentType,
    long ByteCount,
    int ItemIndex,
    int AttachmentIndex);

public sealed record BatchManifest(
    int SchemaVersion,
    Guid BatchId,
    DateTimeOffset CreatedAt,
    string Action,
    IReadOnlyList<ManifestItem> Items)
{
    public const int CurrentSchemaVersion = 1;

    public static JsonSerializerOptions JsonOptions { get; } = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        WriteIndented = true,
        Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        // The type-specific converters must precede JsonStringEnumConverter: the
        // Converters collection wins over [JsonConverter] type attributes, and the
        // first matching converter in the collection claims the enum.
        Converters =
        {
            new UtcIso8601Converter(),
            new ShareActionConverter(),
            new BatchOutcomeKindConverter(),
            new AgentIdConverter(),
            new CollectionStatusConverter(),
            new JsonStringEnumConverter()
        }
    };
}

/// <summary>
/// macOS writes manifest timestamps with <c>JSONEncoder.dateEncodingStrategy = .iso8601</c>,
/// which produces <c>2026-09-23T09:04:42Z</c>. A bare <see cref="DateTimeOffset"/> would emit
/// <c>+00:00</c> instead, so a manifest written by one platform could not be read back by the
/// other. Normalising to the shared <c>Z</c> form keeps both implementations interchangeable
/// and satisfies the "ISO-8601 UTC" contract in the migration plan.
/// </summary>
public sealed class UtcIso8601Converter : JsonConverter<DateTimeOffset>
{
    private const string Format = "yyyy-MM-dd'T'HH:mm:ss'Z'";

    public override DateTimeOffset Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        var text = reader.GetString()
            ?? throw new JsonException("Manifest timestamp was null.");
        return DateTimeOffset.Parse(
            text,
            CultureInfo.InvariantCulture,
            DateTimeStyles.AdjustToUniversal | DateTimeStyles.RoundtripKind);
    }

    public override void Write(Utf8JsonWriter writer, DateTimeOffset value, JsonSerializerOptions options) =>
        writer.WriteStringValue(value.ToUniversalTime().ToString(Format, CultureInfo.InvariantCulture));
}

public sealed record BatchCommitResult(Guid BatchId, string BatchDirectory, BatchManifest Manifest);

/// <summary>
/// A share that has passed validation and whose payload is fully staged — the
/// half-commit the picker flow needs: the helper asks its question while the
/// files are being staged, then finishes in the second half of
/// <see cref="InboxWriter"/> with the intent (or a settled outcome) the answer
/// produced. Nothing is visible to the app until the rename at the end.
/// </summary>
public sealed record StagedShare(
    Guid BatchId,
    string StagingDirectory,
    string ReadyDirectory,
    BatchManifest Manifest);

public sealed class InboxPaths
{
    public InboxPaths(string? root = null)
    {
        Root = root ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "WeChatBridge",
            "Inbox");
    }

    public string Root { get; }
    public string Staging => Path.Combine(Root, "Staging");
    public string Ready => Path.Combine(Root, "Ready");
    public string Failed => Path.Combine(Root, "Failed");
    public string Logs => Path.Combine(Root, "Logs");

    public void EnsureCreated()
    {
        Directory.CreateDirectory(Staging);
        Directory.CreateDirectory(Ready);
        Directory.CreateDirectory(Failed);
        Directory.CreateDirectory(Logs);
    }

    /// <summary>
    /// Removes staging trees that no live share can still be filling. Mirrors
    /// <c>Inbox.pruneStaging</c> on macOS, including its choice to measure age from the
    /// newest timestamp anywhere in the tree: a multi-gigabyte copy only touches the file
    /// being written, so aging a batch by its directory timestamp would delete a share
    /// that is still in progress.
    /// </summary>
    public int PruneStaging(TimeSpan? olderThan = null, DateTimeOffset? now = null)
    {
        var age = olderThan ?? TimeSpan.FromMinutes(30);
        var reference = now ?? DateTimeOffset.UtcNow;
        if (!Directory.Exists(Staging))
            return 0;

        var removed = 0;
        try
        {
            foreach (var candidate in Directory.EnumerateFileSystemEntries(Staging))
            {
                var newest = NewestWriteTime(candidate);
                if (newest is null || reference - newest.Value <= age)
                    continue;
                try
                {
                    if (Directory.Exists(candidate))
                        Directory.Delete(candidate, recursive: true);
                    else
                        File.Delete(candidate);
                    removed++;
                }
                catch (Exception error) when (error is IOException or UnauthorizedAccessException)
                {
                    // Another share may still hold a handle; pruning is a backstop
                    // and must never fail a share — the next pass retries.
                }
            }
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
        }
        return removed;
    }

    private static DateTimeOffset? NewestWriteTime(string path)
    {
        DateTimeOffset? newest = null;
        void Consider(string candidate)
        {
            try
            {
                var stamp = File.GetLastWriteTimeUtc(candidate);
                if (stamp == DateTime.MinValue)
                    return;
                var value = new DateTimeOffset(stamp, TimeSpan.Zero);
                if (newest is null || value > newest.Value)
                    newest = value;
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        }

        Consider(path);
        if (Directory.Exists(path))
        {
            try
            {
                foreach (var child in Directory.EnumerateFileSystemEntries(path, "*", SearchOption.AllDirectories))
                    Consider(child);
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        }
        return newest;
    }
}

/// <summary>
/// Size guards applied while staging a share. The defaults are the PoC contract, and they
/// are injectable so the guards can be exercised without writing gigabyte fixtures.
/// </summary>
public sealed record InboxLimits(long MaxFileBytes, long MaxBatchBytes)
{
    public static InboxLimits Default { get; } = new(InboxWriter.MaxFileBytes, InboxWriter.MaxBatchBytes);
}

public static class InboxWriter
{
    public const long MaxFileBytes = 1_073_741_824;
    public const long MaxBatchBytes = 1_073_741_824;

    /// <param name="action">
    /// Which share-menu entry produced this batch. Written into manifest.json so the
    /// history can say what was asked for even after intent.json is consumed.
    /// </param>
    /// <param name="intent">
    /// The one-shot forward request, written as intent.json inside the staging tree so
    /// it commits atomically with the batch — a share that is durable but whose intent
    /// was lost must not exist. Only meaningful when <see cref="ShareActions.NeedsIntent"/>.
    /// </param>
    public static async Task<BatchCommitResult> CommitAsync(
        InboxPaths paths,
        IReadOnlyList<InboxSourceFile> sources,
        CancellationToken cancellationToken = default,
        InboxLimits? limits = null,
        ShareAction action = ShareAction.Clipboard,
        BatchIntent? intent = null)
    {
        var staged = await StageAsync(paths, sources, cancellationToken, limits, action);
        return await CommitAsync(paths, staged, intent, cancellationToken: cancellationToken);
    }

    /// <summary>
    /// The first half of a commit: validation, payload copy and manifest, all
    /// still inside <c>Staging/</c>. A caller that has a question left to ask —
    /// the helper's entry picker — stages here, asks in parallel, then hands the
    /// answer to <see cref="CommitAsync(InboxPaths, StagedShare, BatchIntent?, BatchOutcome?, CancellationToken)"/>.
    /// </summary>
    public static async Task<StagedShare> StageAsync(
        InboxPaths paths,
        IReadOnlyList<InboxSourceFile> sources,
        CancellationToken cancellationToken = default,
        InboxLimits? limits = null,
        ShareAction action = ShareAction.Clipboard)
    {
        if (sources.Count == 0)
            throw new InboxValidationException("分享中没有可处理的文件。");

        var effectiveLimits = limits ?? InboxLimits.Default;
        paths.EnsureCreated();
        var batchId = Guid.NewGuid();
        var staging = Path.Combine(paths.Staging, $"{batchId:N}.staging");
        var ready = Path.Combine(paths.Ready, batchId.ToString("D"));
        var filesDirectory = Path.Combine(staging, "files");
        var committedItems = new List<ManifestItem>(sources.Count);
        var usedFileNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        long totalBytes = 0;

        try
        {
            Directory.CreateDirectory(filesDirectory);

            for (var index = 0; index < sources.Count; index++)
            {
                cancellationToken.ThrowIfCancellationRequested();
                var source = sources[index];
                // One stat serves validation and the size guards.
                var sourceInfo = ValidateSource(source);
                if (sourceInfo.Length > effectiveLimits.MaxFileBytes)
                    throw new InboxValidationException($"文件过大：{source.DisplayName}");

                totalBytes = checked(totalBytes + sourceInfo.Length);
                if (totalBytes > effectiveLimits.MaxBatchBytes)
                    throw new InboxValidationException("分享批次过大。");

                var safeName = MakeUniqueFileName(SanitizeFileName(source.DisplayName), usedFileNames);
                var relativePath = Path.Combine("files", safeName).Replace('\\', '/');
                var destination = Path.Combine(filesDirectory, safeName);

                await using (var input = new FileStream(source.SourcePath, FileMode.Open, FileAccess.Read, FileShare.Read, 128 * 1024, useAsync: true))
                await using (var output = new FileStream(destination, FileMode.CreateNew, FileAccess.Write, FileShare.None, 128 * 1024, useAsync: true))
                {
                    await input.CopyToAsync(output, cancellationToken);
                }

                committedItems.Add(new ManifestItem(
                    Guid.NewGuid(),
                    safeName,
                    relativePath,
                    source.ContentType,
                    sourceInfo.Length,
                    source.ItemIndex,
                    source.AttachmentIndex));
            }

            var manifest = new BatchManifest(
                BatchManifest.CurrentSchemaVersion,
                batchId,
                DateTimeOffset.UtcNow,
                action.RawValue(),
                committedItems);
            var manifestPath = Path.Combine(staging, "manifest.json");
            await File.WriteAllTextAsync(
                manifestPath,
                JsonSerializer.Serialize(manifest, BatchManifest.JsonOptions),
                cancellationToken);
            return new StagedShare(batchId, staging, ready, manifest);
        }
        catch (Exception error)
        {
            TryDeleteDirectory(staging);
            TryWriteFailure(paths, batchId, error);
            throw;
        }
    }

    /// <summary>
    /// The second half: intent and — when the share is already settled — an
    /// initial state.json written inside the staged tree, then the rename that
    /// publishes the batch. An <paramref name="initialOutcome"/> (the helper's
    /// picker was cancelled) rides the same atomic commit, so the app never
    /// announces or re-asks a share that already has an answer.
    /// </summary>
    public static async Task<BatchCommitResult> CommitAsync(
        InboxPaths paths,
        StagedShare staged,
        BatchIntent? intent,
        BatchOutcome? initialOutcome = null,
        CancellationToken cancellationToken = default,
        string? chatName = null)
    {
        try
        {
            if (intent is not null)
            {
                await File.WriteAllTextAsync(
                    Path.Combine(staged.StagingDirectory, BatchIntent.FileName),
                    JsonSerializer.Serialize(intent, BatchManifest.JsonOptions),
                    cancellationToken);
            }

            if (initialOutcome is not null || chatName is not null)
            {
                var state = BatchState.Initial(staged.Manifest, intent?.Action, intent?.TargetDisplayName);
                if (initialOutcome is not null) state = state.WithOutcome(initialOutcome);
                state = state with { ChatName = chatName,
                    UnannouncedShare = initialOutcome is null && state.Action != ShareAction.Clipboard };
                await File.WriteAllTextAsync(
                    Path.Combine(staged.StagingDirectory, BatchState.FileName),
                    JsonSerializer.Serialize(state, BatchManifest.JsonOptions),
                    cancellationToken);
            }

            Directory.Move(staged.StagingDirectory, staged.ReadyDirectory);
            return new BatchCommitResult(staged.BatchId, staged.ReadyDirectory, staged.Manifest);
        }
        catch (Exception error)
        {
            TryDeleteDirectory(staged.StagingDirectory);
            TryWriteFailure(paths, staged.BatchId, error);
            throw;
        }
    }

    private static FileInfo ValidateSource(InboxSourceFile source)
    {
        // FileInfo.Exists is false for a directory too, so a shared folder lands
        // here exactly as it did under File.Exists.
        var info = string.IsNullOrWhiteSpace(source.SourcePath) ? null : new FileInfo(source.SourcePath);
        if (info is not { Exists: true })
            throw new InboxValidationException($"找不到分享文件：{source.DisplayName}，微信可能已清理临时文件，请重新转发。");
        if ((info.Attributes & FileAttributes.ReparsePoint) != 0)
            throw new InboxValidationException($"不接受符号链接或重解析点：{source.DisplayName}");
        if (!source.DisplayName.EndsWith(".zip", StringComparison.OrdinalIgnoreCase))
            throw new InboxValidationException($"仅支持微信「合并转发」生成的聊天记录压缩包（.zip），当前文件：{source.DisplayName}");
        return info;
    }

    private static string SanitizeFileName(string name)
    {
        var leaf = Path.GetFileName(name);
        if (string.IsNullOrWhiteSpace(leaf))
            throw new InboxValidationException("分享文件名为空。");
        if (leaf.Any(char.IsControl) || leaf is "." or "..")
            throw new InboxValidationException("分享文件名不安全。");

        var invalid = Path.GetInvalidFileNameChars();
        var sanitized = new string(leaf.Select(character => invalid.Contains(character) ? '_' : character).ToArray()).Trim();
        if (string.IsNullOrWhiteSpace(sanitized))
            throw new InboxValidationException("分享文件名不安全。");
        return sanitized;
    }

    private static string MakeUniqueFileName(string name, ISet<string> usedNames)
    {
        if (usedNames.Add(name))
            return name;

        var stem = Path.GetFileNameWithoutExtension(name);
        var extension = Path.GetExtension(name);
        for (var index = 2; ; index++)
        {
            var candidate = $"{stem} ({index}){extension}";
            if (usedNames.Add(candidate))
                return candidate;
        }
    }

    private static void TryDeleteDirectory(string path)
    {
        try
        {
            if (Directory.Exists(path))
                Directory.Delete(path, recursive: true);
        }
        catch
        {
            // Cleanup must never hide the original share failure.
        }
    }

    private static void TryWriteFailure(InboxPaths paths, Guid batchId, Exception error)
    {
        try
        {
            paths.EnsureCreated();
            var failurePath = Path.Combine(paths.Failed, $"{batchId:D}.json");
            var payload = new
            {
                schemaVersion = BatchManifest.CurrentSchemaVersion,
                batchId,
                createdAt = DateTimeOffset.UtcNow,
                message = error.Message
            };
            File.WriteAllText(failurePath, JsonSerializer.Serialize(payload, BatchManifest.JsonOptions));
        }
        catch
        {
            // Diagnostics are best effort; the caller still receives the original error.
        }
    }
}

public sealed class InboxValidationException(string message) : Exception(message);

public static class InboxLogger
{
    private static readonly object Gate = new();

    /// <summary>Lines held by <see cref="Hold"/>, already stamped with their own time.</summary>
    private static List<string>? _held;

    public static void Write(InboxPaths paths, string message, Exception? error = null)
    {
        try
        {
            var line = $"{DateTimeOffset.UtcNow:O} {message}" + (error is null ? string.Empty : $" | {error}")
                + Environment.NewLine;
            lock (Gate)
            {
                if (_held is not null)
                    _held.Add(line);
                else
                    Append(paths, line);
            }
        }
        catch
        {
            // Logging must not break the share path.
        }
    }

    /// <summary>
    /// Keeps lines in memory until <see cref="Release"/> — for the stub, whose
    /// path to the pipe write should not pay a file append per trace line.
    /// </summary>
    public static void Hold()
    {
        lock (Gate) _held ??= [];
    }

    /// <summary>Writes the held lines in one append and returns to writing directly.</summary>
    public static void Release(InboxPaths paths)
    {
        try
        {
            lock (Gate)
            {
                var held = _held;
                _held = null;
                if (held is { Count: > 0 })
                    Append(paths, string.Concat(held));
            }
        }
        catch
        {
        }
    }

    private static void Append(InboxPaths paths, string text)
    {
        var file = Path.Combine(paths.Logs, "windows.log");
        // The directory is created on the first miss, not stat'ed on every line.
        try { File.AppendAllText(file, text); }
        catch (DirectoryNotFoundException) { Directory.CreateDirectory(paths.Logs); File.AppendAllText(file, text); }
    }
}

/// <summary>One file sent over the ShareTarget named pipe — paths travel, StorageFile objects cannot.</summary>
public sealed record ShareIpcItem(
    [property: JsonPropertyName("path")] string Path,
    [property: JsonPropertyName("name")] string Name,
    [property: JsonPropertyName("contentType")] string? ContentType);

/// <summary>
/// Request sent from the native ShareTarget forwarder (or the compat-layer shim)
/// to the resident main process. <see cref="Action"/>, <see cref="Text"/>, and
/// <see cref="Uri"/> are optional so legacy peers and C++ TransferTargetShim
/// stay wire-compatible.
/// </summary>
public sealed record ShareIpcPayload(
    [property: JsonPropertyName("items")] List<ShareIpcItem>? Items,
    [property: JsonPropertyName("abort")] string? Abort,
    [property: JsonPropertyName("action")]
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    string? Action = null,
    [property: JsonPropertyName("text")]
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    string? Text = null,
    [property: JsonPropertyName("uri")]
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    string? Uri = null);

/// <summary>Single-line JSON reply sent by the keeper once the batch is committed or rejected.</summary>
public sealed record ShareIpcReply(
    [property: JsonPropertyName("ok")] bool Ok,
    [property: JsonPropertyName("error")] string? Error);

[JsonSerializable(typeof(ShareIpcPayload))]
[JsonSerializable(typeof(ShareIpcReply))]
internal sealed partial class ShareIpcJsonContext : JsonSerializerContext
{
}

public enum SharePipeSendStatus
{
    Replied,
    NotListening,
    AccessDenied,
    SendFailed,
    DisconnectedBeforeReply,
    ReplyTimedOut,
    InvalidReply,
}

public sealed record SharePipeSendResult(
    SharePipeSendStatus Status,
    ShareIpcReply? Reply = null,
    Exception? Error = null);

/// <summary>
/// Named-pipe client/server framing shared by ShareTarget and unit tests.
/// Preserves the single-line newline-terminated JSON protocol spoken by C++ InboxHandoff.cpp.
/// </summary>
public static class SharePipeTransport
{
    public const string DefaultPipeName = "WeChatBridge.ShareTarget.Pipe";
    public static readonly TimeSpan DefaultConnectTimeout = TimeSpan.FromMilliseconds(1500);
    public static readonly TimeSpan DefaultConnectRetryDelay = TimeSpan.FromMilliseconds(50);
    /// <summary>Covers two queued 90s picker budgets plus staging slack so concurrent shares do not falsely time out.</summary>
    public static readonly TimeSpan DefaultReplyTimeout = TimeSpan.FromSeconds(210);

    public static readonly JsonSerializerOptions JsonOptions = new()
    {
        Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        // Generated metadata first: a freshly started stub serializes its one
        // payload without paying the reflection warm-up.
        TypeInfoResolver = JsonTypeInfoResolver.Combine(ShareIpcJsonContext.Default, new DefaultJsonTypeInfoResolver()),
    };

    private static readonly UTF8Encoding Utf8NoBom = new(encoderShouldEmitUTF8Identifier: false);

    public static async Task<SharePipeSendResult> SendAsync(
        string pipeName,
        ShareIpcPayload payload,
        TimeSpan? connectTimeout = null,
        TimeSpan? replyTimeout = null,
        TimeSpan? connectRetryDelay = null,
        CancellationToken cancellationToken = default,
        Action? onSent = null)
    {
        var connectBudget = connectTimeout ?? DefaultConnectTimeout;
        var retryDelay = connectRetryDelay ?? DefaultConnectRetryDelay;
        var replyBudget = replyTimeout ?? DefaultReplyTimeout;

        using var pipe = new NamedPipeClientStream(".", pipeName, PipeDirection.InOut, PipeOptions.Asynchronous);
        var deadline = Environment.TickCount64 + Math.Max(1, (long)connectBudget.TotalMilliseconds);
        Exception? lastConnectError = null;
        var connected = false;

        while (!connected)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var remainingMs = (int)Math.Clamp(deadline - Environment.TickCount64, 1, 250);
            try
            {
                await pipe.ConnectAsync(remainingMs, cancellationToken).ConfigureAwait(false);
                connected = true;
            }
            catch (UnauthorizedAccessException error)
            {
                return new SharePipeSendResult(SharePipeSendStatus.AccessDenied, Error: error);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception error) when (error is TimeoutException or IOException or OperationCanceledException)
            {
                lastConnectError = error;
                if (Environment.TickCount64 >= deadline)
                    return new SharePipeSendResult(SharePipeSendStatus.NotListening, Error: lastConnectError);
                var sleepMs = (int)Math.Min(Math.Max(1, (long)retryDelay.TotalMilliseconds), Math.Max(1, deadline - Environment.TickCount64));
                await Task.Delay(sleepMs, cancellationToken).ConfigureAwait(false);
            }
        }

        GrantForeground(pipe);
        try
        {
            var json = JsonSerializer.Serialize(payload, JsonOptions) + "\n";
            var bytes = Utf8NoBom.GetBytes(json);
            await pipe.WriteAsync(bytes, 0, bytes.Length, cancellationToken).ConfigureAwait(false);
            PerfTrace.Mark("stub.pipe_sent");
            onSent?.Invoke();
        }
        catch (UnauthorizedAccessException error)
        {
            return new SharePipeSendResult(SharePipeSendStatus.AccessDenied, Error: error);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception error)
        {
            return new SharePipeSendResult(SharePipeSendStatus.SendFailed, Error: error);
        }

        try
        {
            var line = await BoundedLineReader.ReadAsync(pipe, timeout: replyBudget, cancellationToken: cancellationToken)
                .ConfigureAwait(false);
            if (line is null)
                return new SharePipeSendResult(SharePipeSendStatus.DisconnectedBeforeReply);
            var reply = JsonSerializer.Deserialize<ShareIpcReply>(line, JsonOptions);
            return reply is null
                ? new SharePipeSendResult(SharePipeSendStatus.InvalidReply)
                : new SharePipeSendResult(SharePipeSendStatus.Replied, reply);
        }
        catch (InboxValidationException error) when (error.Message.Contains("超时", StringComparison.Ordinal))
        {
            return new SharePipeSendResult(SharePipeSendStatus.ReplyTimedOut, Error: error);
        }
        catch (JsonException error)
        {
            return new SharePipeSendResult(SharePipeSendStatus.InvalidReply, Error: error);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception error)
        {
            return new SharePipeSendResult(SharePipeSendStatus.DisconnectedBeforeReply, Error: error);
        }
    }

    /// <summary>The share activation holds the foreground right; the keeper whose picker must take focus does not.</summary>
    private static void GrantForeground(NamedPipeClientStream pipe)
    {
        try { if (GetNamedPipeServerProcessId(pipe.SafePipeHandle, out var pid)) AllowSetForegroundWindow(pid); }
        catch { /* best effort */ }
    }

    [DllImport("kernel32.dll")]
    private static extern bool GetNamedPipeServerProcessId(SafeHandle pipe, out uint serverProcessId);

    [DllImport("user32.dll")]
    private static extern bool AllowSetForegroundWindow(uint processId);

    public static async Task WriteReplyAsync(Stream pipe, ShareIpcReply reply, CancellationToken cancellationToken = default)
    {
        var bytes = Utf8NoBom.GetBytes(JsonSerializer.Serialize(reply, JsonOptions) + "\n");
        await pipe.WriteAsync(bytes, 0, bytes.Length, cancellationToken).ConfigureAwait(false);
        // Do not call FlushAsync on PipeStream: FlushFileBuffers blocks until the
        // peer drains the pipe, which deadlocks if the peer has not started reading
        // yet (e.g. when rejecting an unauthorized client before reading its request).
        if (pipe is not PipeStream)
            await pipe.FlushAsync(cancellationToken).ConfigureAwait(false);
    }
}

/// <summary>
/// Resolves <c>WeChatBridge.Windows.exe</c> across standard, legacy <c>share-target\</c>,
/// and custom non-C-drive install layouts so ShareTarget never silently fails to wake the host.
/// </summary>
public static class MainProcessLocator
{
    public const string MainExecutableName = "WeChatBridge.Windows.exe";
    public const string AppRegistrySubKey = @"Software\WeChatBridge";
    public const string RunRegistrySubKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    public const string RunRegistryValueName = "WeChatBridge.Windows";

    public static string? FindExecutable(
        string? baseDirectory,
        Func<string, bool>? fileExists = null,
        Func<string, string, string?>? readHkcuString = null,
        Func<string?>? getLocalAppData = null)
    {
        var exists = fileExists ?? File.Exists;
        foreach (var candidate in EnumerateCandidates(baseDirectory, readHkcuString, getLocalAppData))
        {
            if (!string.IsNullOrWhiteSpace(candidate) && exists(candidate))
                return candidate;
        }
        return null;
    }

    public static IReadOnlyList<string> EnumerateCandidates(
        string? baseDirectory,
        Func<string, string, string?>? readHkcuString = null,
        Func<string?>? getLocalAppData = null)
    {
        var candidates = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        void Add(string? path)
        {
            if (string.IsNullOrWhiteSpace(path))
                return;
            var trimmed = path.Trim().Trim('"');
            if (trimmed.Length == 0)
                return;
            if (seen.Add(trimmed))
                candidates.Add(trimmed);
        }

        void AddInDirectory(string? directory)
        {
            if (string.IsNullOrWhiteSpace(directory))
                return;
            var clean = directory.Trim().Trim('"').TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            if (clean.Length == 0)
                return;
            Add(Path.Combine(clean, MainExecutableName));
        }

        if (!string.IsNullOrWhiteSpace(baseDirectory))
        {
            AddInDirectory(baseDirectory);
            try
            {
                var parent = new DirectoryInfo(baseDirectory).Parent?.FullName;
                AddInDirectory(parent);
            }
            catch
            {
            }
        }

        if (readHkcuString is not null)
        {
            foreach (var valueName in new[] { "InstallDir", "InstallLocation", "InstallFolder", "AppDir" })
            {
                try { AddInDirectory(readHkcuString(AppRegistrySubKey, valueName)); }
                catch { }
            }

            try
            {
                var runCommand = readHkcuString(RunRegistrySubKey, RunRegistryValueName);
                Add(ExtractExecutablePathFromCommandLine(runCommand));
            }
            catch
            {
            }
        }

        try
        {
            var localAppData = getLocalAppData is not null
                ? getLocalAppData()
                : Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            if (!string.IsNullOrWhiteSpace(localAppData))
                AddInDirectory(Path.Combine(localAppData, "WeChatBridge", "App"));
        }
        catch
        {
        }

        return candidates;
    }

    public static string? ExtractExecutablePathFromCommandLine(string? commandLine)
    {
        if (string.IsNullOrWhiteSpace(commandLine))
            return null;
        var span = commandLine.AsSpan().Trim();
        if (span.Length == 0)
            return null;
        if (span[0] == '"')
        {
            var endQuote = span.Slice(1).IndexOf('"');
            return endQuote > 0 ? span.Slice(1, endQuote).ToString().Trim() : null;
        }
        var exeIndex = span.IndexOf(".exe", StringComparison.OrdinalIgnoreCase);
        if (exeIndex >= 0)
            return span.Slice(0, exeIndex + 4).ToString().Trim();
        var space = span.IndexOf(' ');
        return (space > 0 ? span.Slice(0, space) : span).ToString().Trim();
    }
}
