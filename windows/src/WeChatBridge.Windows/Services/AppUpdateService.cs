using System.Diagnostics;
using System.Reflection;
using System.Windows;
using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Core.Updates;

namespace WeChatBridge.Windows.Services;

/// <summary>
/// Pluggable backend for <see cref="MainViewModel"/>'s update state machine.
/// Production uses <see cref="CreateDefault"/> (multi-source <see cref="UpdateFeedClient"/>,
/// <see cref="UpdateDownloader"/>, <see cref="UpdateInstaller.LaunchAndHandoff"/>,
/// default browser launch and <see cref="Application.Shutdown"/>); tests inject
/// deterministic in-memory delegates with zero network or process side effects.
/// </summary>
public sealed record AppUpdateBackend
{
    public required Func<UpdateSourceConfig, UpdateVersion, int?, CancellationToken, Task<UpdateCheckResult>> CheckAsync { get; init; }
    public required Func<UpdateManifest, IProgress<UpdateDownloadProgress>?, CancellationToken, Task<UpdateDownloadResult>> DownloadAsync { get; init; }
    public required Func<string, string, UpdateHandoffResult> VerifyAndLaunchHandoff { get; init; }
    public required Action<string> OpenUrl { get; init; }
    public required Action ShutdownApp { get; init; }
    public required Func<DateTimeOffset> UtcNow { get; init; }
    public required Func<UpdateVersion> CurrentVersion { get; init; }
    public required Func<int?> CurrentOsBuild { get; init; }

    public static AppUpdateBackend CreateDefault() => new()
    {
        CheckAsync = static async (config, currentVersion, currentOsBuild, ct) =>
        {
            using var client = new UpdateFeedClient(config);
            return await client.CheckForUpdateAsync(currentVersion, currentOsBuild, ct).ConfigureAwait(false);
        },
        DownloadAsync = static async (manifest, progress, ct) =>
        {
            using var downloader = new UpdateDownloader();
            return await downloader.DownloadAsync(manifest, progress, ct).ConfigureAwait(false);
        },
        VerifyAndLaunchHandoff = static (installerPath, expectedSha256) =>
            UpdateInstaller.LaunchAndHandoff(
                installerPath,
                expectedSha256,
                currentProcessId: Environment.ProcessId,
                relaunchExecutablePath: Environment.ProcessPath),
        OpenUrl = static url =>
        {
            try
            {
                Process.Start(new ProcessStartInfo { FileName = url, UseShellExecute = true });
            }
            catch
            {
                // A missing browser is not worth an error dialog.
            }
        },
        ShutdownApp = static () =>
        {
            var app = Application.Current;
            if (app is null)
                return;
            if (app.Dispatcher.CheckAccess())
                app.Shutdown();
            else
                app.Dispatcher.BeginInvoke(() => app.Shutdown());
        },
        UtcNow = static () => DateTimeOffset.UtcNow,
        CurrentVersion = ReadCurrentVersion,
        CurrentOsBuild = static () => Environment.OSVersion.Version.Build,
    };

    /// <summary>Reads the running app's semantic version from AssemblyInformationalVersion.</summary>
    public static UpdateVersion ReadCurrentVersion()
    {
        var informational = Assembly.GetExecutingAssembly()
            .GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion;
        if (UpdateVersion.TryParseInformationalVersion(informational, out var parsed))
            return parsed;
        return UpdateVersion.FromSystemVersion(UpdateChecker.Current);
    }

    /// <summary>Maps an <see cref="UpdateSourceKind"/> to its localized display label.</summary>
    public static string FormatSourceLabel(UpdateSourceKind? source) => source switch
    {
        UpdateSourceKind.Cnb => L10n.Text("腾讯 CNB"),
        UpdateSourceKind.GitHub => L10n.Text("GitHub"),
        UpdateSourceKind.Lanzou => L10n.Text("蓝奏云"),
        UpdateSourceKind.CustomFeed => L10n.Text("自定义源"),
        _ => string.Empty,
    };

    /// <summary>Formats download progress (received / total + speed) for UI display.</summary>
    public static string FormatDownloadProgress(UpdateDownloadProgress progress)
    {
        var received = ByteText.Format(Math.Max(0L, progress.BytesReceived));
        var speedBytes = Math.Max(0L, (long)Math.Round(progress.BytesPerSecond));
        var speed = ByteText.Format(speedBytes);
        if (progress.TotalBytes is > 0)
        {
            var total = ByteText.Format(progress.TotalBytes.Value);
            return L10n.Format($"{received} / {total} · {speed}/s");
        }
        return L10n.Format($"{received} · {speed}/s");
    }
}
