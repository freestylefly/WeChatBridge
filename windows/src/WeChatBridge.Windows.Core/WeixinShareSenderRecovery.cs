using System.Diagnostics;

namespace WeChatBridge.Windows.Core;

/// <summary>
/// Recovers from a known bug in WeChat 4.x's Windows share helper
/// (<c>WinWeixinShare\*\extracted\shareSender.exe</c>): the helper creates its
/// Cloud Files sync root under <c>%TEMP%\WeixinShare\Placeholders</c> only once
/// at process startup. Once that temp folder is cleaned or the sync root
/// disconnects, <c>CfCreatePlaceholders</c> fails without reconnecting and the
/// helper silently falls back to Microsoft's sample text-only DataPackage
/// (<c>Win32 TransferTarget sample</c> / <c>Hello from a Win32 app using TransferTarget.</c>)
/// with no <c>StorageItems</c>, even though WeChat has already written the real
/// chat archive ZIP to <c>xwechat_files\*\temp\tmp_records\</c>.
/// </summary>
public static class WeixinShareSenderRecovery
{
    public const string SampleTitle = "Win32 TransferTarget sample";
    public const string SampleDescription = "Shared via TransferTargetWatcher";
    public const string SampleText = "Hello from a Win32 app using TransferTarget.";
    public const string ShareSenderProcessName = "shareSender";

    public static readonly TimeSpan DefaultFreshnessWindow = TimeSpan.FromSeconds(15);
    private static readonly TimeSpan MaxFutureSkew = TimeSpan.FromSeconds(5);

    /// <summary>
    /// Identifies the exact text-only sample payload that WeChat's
    /// <c>shareSender.exe</c> emits when placeholder creation fails. Requiring
    /// either the exact sample body or both sample metadata fields prevents
    /// false positives on legitimate non-file shares from other apps.
    /// </summary>
    public static bool IsSampleFallbackPayload(string? title, string? description, string? text)
    {
        if (string.Equals(text?.Trim(), SampleText, StringComparison.Ordinal))
            return true;

        return string.Equals(title?.Trim(), SampleTitle, StringComparison.Ordinal)
            && string.Equals(description?.Trim(), SampleDescription, StringComparison.Ordinal);
    }

    /// <summary>
    /// Discovers WeChat 4.x <c>xwechat_files</c> root directories from
    /// <c>%APPDATA%\Tencent\xwechat\config\*.ini</c> (and <c>All Users\config</c>),
    /// falling back to <c>MyDocuments\xwechat_files</c>.
    /// </summary>
    public static IReadOnlyList<string> DiscoverWeChatFilesRoots(
        string? roamingAppData = null,
        string? myDocuments = null)
    {
        var appData = roamingAppData ?? Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);
        var docs = myDocuments ?? Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments);
        var candidates = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        void AddRoot(string? dir)
        {
            if (string.IsNullOrWhiteSpace(dir))
                return;
            string full;
            try
            {
                full = Path.GetFullPath(dir.Trim());
            }
            catch
            {
                return;
            }

            if (Directory.Exists(full) && seen.Add(full))
                candidates.Add(full);
        }

        if (!string.IsNullOrWhiteSpace(appData))
        {
            var configDirs = new[]
            {
                Path.Combine(appData, "Tencent", "xwechat", "config"),
                Path.Combine(appData, "Tencent", "xwechat", "All Users", "config")
            };

            foreach (var configDir in configDirs)
            {
                if (!Directory.Exists(configDir))
                    continue;

                IEnumerable<string> iniFiles;
                try
                {
                    iniFiles = Directory.EnumerateFiles(configDir, "*.ini", SearchOption.TopDirectoryOnly);
                }
                catch
                {
                    continue;
                }

                foreach (var iniFile in iniFiles)
                {
                    string[] lines;
                    try
                    {
                        lines = File.ReadAllLines(iniFile);
                    }
                    catch
                    {
                        continue;
                    }

                    foreach (var rawLine in lines)
                    {
                        var line = rawLine.Trim();
                        if (string.IsNullOrEmpty(line))
                            continue;

                        if (string.Equals(line, "MyDocument:", StringComparison.OrdinalIgnoreCase))
                        {
                            if (!string.IsNullOrWhiteSpace(docs))
                                AddRoot(Path.Combine(docs, "xwechat_files"));
                            continue;
                        }

                        if (!Path.IsPathRooted(line))
                            continue;

                        var trimmed = line.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
                        if (string.Equals(Path.GetFileName(trimmed), "xwechat_files", StringComparison.OrdinalIgnoreCase))
                        {
                            AddRoot(trimmed);
                        }
                        else
                        {
                            AddRoot(Path.Combine(trimmed, "xwechat_files"));
                            AddRoot(trimmed);
                        }
                    }
                }
            }
        }

        if (!string.IsNullOrWhiteSpace(docs))
            AddRoot(Path.Combine(docs, "xwechat_files"));

        return candidates;
    }

    /// <summary>
    /// Locates the newest valid ZIP exported by WeChat into
    /// <c>&lt;xwechat_files&gt;\&lt;account&gt;\temp\tmp_records\*.zip</c>
    /// within <paramref name="maxAge"/> of <paramref name="now"/>.
    /// </summary>
    public static string? FindRecentTempArchive(
        IEnumerable<string> weChatFilesRoots,
        DateTimeOffset? now = null,
        TimeSpan? maxAge = null)
    {
        var reference = now ?? DateTimeOffset.UtcNow;
        var window = maxAge ?? DefaultFreshnessWindow;
        string? bestPath = null;
        var bestWriteUtc = DateTimeOffset.MinValue;
        var bestCreateUtc = DateTimeOffset.MinValue;

        foreach (var root in weChatFilesRoots)
        {
            if (string.IsNullOrWhiteSpace(root) || !Directory.Exists(root))
                continue;

            IEnumerable<string> accountDirs;
            try
            {
                accountDirs = Directory.EnumerateDirectories(root);
            }
            catch
            {
                continue;
            }

            foreach (var accountDir in accountDirs)
            {
                var tmpRecords = Path.Combine(accountDir, "temp", "tmp_records");
                if (!Directory.Exists(tmpRecords))
                    continue;

                IEnumerable<string> zipFiles;
                try
                {
                    zipFiles = Directory.EnumerateFiles(tmpRecords, "*.zip", SearchOption.TopDirectoryOnly);
                }
                catch
                {
                    continue;
                }

                foreach (var zipPath in zipFiles)
                {
                    FileInfo info;
                    try
                    {
                        info = new FileInfo(zipPath);
                        if (!info.Exists
                            || (info.Attributes & FileAttributes.ReparsePoint) != 0
                            || info.Length < 22)
                            continue;
                    }
                    catch
                    {
                        continue;
                    }

                    var writeUtc = new DateTimeOffset(info.LastWriteTimeUtc, TimeSpan.Zero);
                    var age = reference - writeUtc;
                    if (age > window || age < -MaxFutureSkew)
                        continue;

                    if (!HasZipSignature(zipPath))
                        continue;

                    var createUtc = new DateTimeOffset(info.CreationTimeUtc, TimeSpan.Zero);
                    if (bestPath is null
                        || writeUtc > bestWriteUtc
                        || (writeUtc == bestWriteUtc && createUtc > bestCreateUtc))
                    {
                        bestPath = info.FullName;
                        bestWriteUtc = writeUtc;
                        bestCreateUtc = createUtc;
                    }
                }
            }
        }

        return bestPath;
    }

    public static string? TryFindRecentTempArchive(
        DateTimeOffset? now = null,
        TimeSpan? maxAge = null) =>
        FindRecentTempArchive(DiscoverWeChatFilesRoots(), now, maxAge);

    /// <summary>
    /// Guards process termination so only WeChat's official
    /// <c>WinWeixinShare</c> plugin binary can ever be reset.
    /// </summary>
    public static bool IsOfficialWeixinShareSenderPath(string? executablePath)
    {
        if (string.IsNullOrWhiteSpace(executablePath))
            return false;

        var normalized = executablePath.Trim().Replace('/', '\\');
        var fileName = Path.GetFileName(normalized);
        if (!string.Equals(fileName, "shareSender.exe", StringComparison.OrdinalIgnoreCase))
            return false;

        return normalized.Contains(
            @"\Tencent\xwechat\xplugin\plugins\WinWeixinShare\",
            StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>
    /// Terminates the broken WeChat <c>shareSender.exe</c> helper so WeChat
    /// respawns a clean instance on the next share and recreates its Cloud
    /// Files placeholder directory.
    /// </summary>
    public static int TryResetBrokenShareSender(Action<string>? log = null)
    {
        var resetCount = 0;
        Process[] candidates;
        try
        {
            candidates = Process.GetProcessesByName(ShareSenderProcessName);
        }
        catch
        {
            return 0;
        }

        foreach (var process in candidates)
        {
            using (process)
            {
                string? exePath;
                try
                {
                    exePath = process.MainModule?.FileName;
                }
                catch
                {
                    continue;
                }

                if (!IsOfficialWeixinShareSenderPath(exePath))
                    continue;

                try
                {
                    var pid = process.Id;
                    process.Kill();
                    resetCount++;
                    log?.Invoke($"已自动结束异常的微信转发插件 shareSender.exe（PID={pid}），下次转发将由微信自动重建占位符目录。");
                }
                catch (Exception error)
                {
                    log?.Invoke($"自动重置微信转发插件 shareSender.exe 失败：{error.Message}");
                }
            }
        }

        return resetCount;
    }

    private static bool HasZipSignature(string path)
    {
        try
        {
            Span<byte> header = stackalloc byte[4];
            using var stream = new FileStream(
                path,
                FileMode.Open,
                FileAccess.Read,
                FileShare.ReadWrite | FileShare.Delete);
            if (stream.Read(header) < 4)
                return false;

            return header[0] == (byte)'P'
                && header[1] == (byte)'K'
                && ((header[2] == 0x03 && header[3] == 0x04)
                    || (header[2] == 0x05 && header[3] == 0x06));
        }
        catch
        {
            return false;
        }
    }
}
