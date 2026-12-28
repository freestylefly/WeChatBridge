using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows;
using Microsoft.Win32;
using WeChatBridge.Windows.Core;

namespace WeChatBridge.Windows.Services;

/// <summary>Structured compatibility state for the Weixin share-panel API.</summary>
public enum CompatLayerState
{
    /// <summary>x64 Windows with usable native TransferTargetWatcher (26100.7015+ / 26200+).</summary>
    NativeReady,
    /// <summary>Compat layer installed and TransferTargetWatcher activation succeeds.</summary>
    CompatActive,
    /// <summary>x64 Windows already provides usable native API, but compat-layer artifacts remain.</summary>
    CompatLeftover,
    /// <summary>x64 Windows lacks usable API (Win10 / Win11 23H2 / early 24H2 &lt; 26100.7015).</summary>
    NeedsCompatX64,
    /// <summary>ARM64 Windows ≥26100: native TransferTargets.dll is ARM64-only; x64 WeChat needs slim compat mode.</summary>
    NeedsCompatArm64,
    /// <summary>Compat layer artifacts exist, but RoGetActivationFactory still fails (broken/missing CRT/AV/WU overwrite).</summary>
    CompatBroken,
    /// <summary>ARM64 Windows &lt; 26100: WeChat gates on build number before calling API, so compat layer cannot help.</summary>
    UnsupportedArm64Pre26100,
}

/// <summary>Offline compat-layer lifecycle action invoked from the app UI.</summary>
public enum CompatLayerAction
{
    Install,
    Repair,
    Uninstall,
}

/// <summary>Outcome of an elevated offline compat-layer script invocation.</summary>
public enum CompatActionOutcome
{
    Succeeded,
    CanceledByUser,
    PayloadMissing,
    Failed,
}

public sealed record CompatActionResult(
    CompatActionOutcome Outcome,
    int? ExitCode,
    string Message)
{
    public bool Succeeded => Outcome == CompatActionOutcome.Succeeded;
    public bool Canceled => Outcome == CompatActionOutcome.CanceledByUser;
}

/// <summary>Located bundled compat\ payload under the application directory.</summary>
public sealed record BundledCompatPayload(
    string RootDirectory,
    string? ManageScriptPath,
    string? InstallScriptPath,
    string? UninstallScriptPath,
    IReadOnlyList<string> MissingFiles,
    bool IsComplete)
{
    public bool CanInstallOrRepair => IsComplete && (ManageScriptPath is not null || InstallScriptPath is not null);
    public bool CanUninstall => ManageScriptPath is not null || UninstallScriptPath is not null;
}

public sealed record CompatLayerAssessment(
    CompatLayerState State,
    int OsBuild,
    int OsUbr,
    Architecture OsArchitecture,
    bool NativeDllExists,
    int ActivationHResult,
    string? CompatEvidence,
    bool LaunchHooksMissing = false,
    IReadOnlyList<string>? SecuritySoftware = null)
{
    public bool CanActivateWatcher => ActivationHResult == 0;
    public bool NeedsAttention => State is CompatLayerState.NeedsCompatX64
        or CompatLayerState.NeedsCompatArm64
        or CompatLayerState.CompatBroken
        or CompatLayerState.UnsupportedArm64Pre26100;
    public bool CanInstallCompatLayer => State is CompatLayerState.NeedsCompatX64
        or CompatLayerState.NeedsCompatArm64
        or CompatLayerState.CompatBroken;
    public bool HasCompatArtifacts => !string.IsNullOrWhiteSpace(CompatEvidence);
    public bool CanUninstallCompatLayer => State is CompatLayerState.CompatLeftover
        or CompatLayerState.CompatBroken
        or CompatLayerState.CompatActive
        || HasCompatArtifacts;
    public string FormattedBuild => OsUbr > 0 ? $"{OsBuild}.{OsUbr}" : OsBuild.ToString();
    public string FormattedHResult => $"0x{unchecked((uint)ActivationHResult):X8}";
}

/// <summary>
/// Single source of truth for Weixin share-panel compatibility detection and
/// offline bundled compat-layer management (<c>&lt;AppBaseDir&gt;\compat\</c>).
/// Matches the unified installer's OS Build + UBR + architecture + TransferTargets.dll
/// rules so the installer, onboarding wizard, and General settings pane never drift.
/// </summary>
public static class CompatLayerStatus
{
    public const string InstallDir = @"C:\Program Files\TransferTargetShim";
    public const string LegacyWorkDir = @"C:\TTShim";
    public const string BundledCompatDirName = "compat";
    public const string ManageScriptName = "Manage-CompatLayer.ps1";
    public const string InstallScriptName = "Install-CompatLayer.ps1";
    public const string UninstallScriptName = "Uninstall-CompatLayer.ps1";
    public const int NativeApiMinBuild = 26100;
    public const int NativeApiMinUbr = 7015;
    private const string CurrentVersionKey = @"SOFTWARE\Microsoft\Windows NT\CurrentVersion";
    private const string IfeoRoot = @"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options";
    private const string ClassRoot = @"SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId";
    private const string NamespacePrefix = "Windows.ApplicationModel.DataTransfer";
    private const int ErrorCancelled = 1223;
    /// <summary>Manage-CompatLayer.ps1 exit code when an IFEO Debugger write was denied.</summary>
    public const int IfeoBlockedExitCode = 7;
    private static readonly TimeSpan ActionTimeout = TimeSpan.FromMinutes(2);
    private static readonly string[] HookedImages = ["Weixin.exe", "shareSender.exe"];
    private static readonly string[] RegisteredClasses =
        ["TransferTarget", "TransferTargetWatcher", "TransferTargetDiscoveryOptions"];
    private static readonly string[] LegacyBinaryFiles =
        ["TransferTargetShim.dll", "WeiLaunch.exe"];
    private static readonly string[] RequiredCorePayloadFiles =
    [
        "TransferTargetShim.dll",
        "WeiLaunch.exe",
        "shim.ps1",
        "Windows.ApplicationModel.DataTransfer.winmd",
    ];

    private static bool _promptShown;

    /// <summary>Legacy single-parameter build check (kept for binary/test compatibility).</summary>
    public static bool OsProvidesRealApi(int build) => build >= NativeApiMinBuild;

    /// <summary>
    /// Exact OS build+UBR check: TransferTargetWatcher shipped in Windows 11 24H2
    /// KB5067036 (build 26100.7015+). Early 24H2 builds (26100.1–26100.7014) do
    /// NOT contain TransferTargets.dll.
    /// </summary>
    public static bool OsProvidesRealApi(int build, int ubr) =>
        build > NativeApiMinBuild || (build == NativeApiMinBuild && ubr >= NativeApiMinUbr);

    /// <summary>
    /// Whether the OS-native API can actually be used by x64 WeChat — true on
    /// x64 ≥26100 only (legacy overload without UBR/DLL check).
    /// </summary>
    public static bool OsProvidesUsableApi(int build) =>
        OsProvidesRealApi(build) && RuntimeInformation.OSArchitecture == Architecture.X64;

    /// <summary>
    /// Full usability check incorporating build, UBR, OS CPU architecture, and
    /// physical presence of %SystemRoot%\System32\TransferTargets.dll.
    /// </summary>
    public static bool OsProvidesUsableApi(int build, int ubr, Architecture osArchitecture, bool nativeDllExists = true) =>
        OsProvidesRealApi(build, ubr) && nativeDllExists && osArchitecture == Architecture.X64;

    public static int ReadCurrentBuild()
    {
        try
        {
            using var key = Registry.LocalMachine.OpenSubKey(CurrentVersionKey);
            var raw = key?.GetValue("CurrentBuildNumber") ?? key?.GetValue("CurrentBuild");
            if (raw is int i && i > 0)
                return i;
            if (int.TryParse(raw?.ToString(), out var parsed) && parsed > 0)
                return parsed;
        }
        catch
        {
            // Fall back to Environment.OSVersion when registry access fails.
        }
        return Environment.OSVersion.Version.Build;
    }

    public static int ReadCurrentUbr()
    {
        try
        {
            using var key = Registry.LocalMachine.OpenSubKey(CurrentVersionKey);
            var raw = key?.GetValue("UBR");
            return raw is int i ? i : int.TryParse(raw?.ToString(), out var parsed) ? parsed : 0;
        }
        catch
        {
            return 0;
        }
    }

    public static bool SystemHasNativeTransferTargetsDll()
    {
        try
        {
            var path = Path.Combine(Environment.SystemDirectory, "TransferTargets.dll");
            return File.Exists(path);
        }
        catch
        {
            return false;
        }
    }

    /// <summary>Whether an IFEO Debugger command line points at the layer's launcher.</summary>
    public static bool IsCompatLayerDebugger(string? debugger) =>
        ExecutableOf(debugger) is { } exe &&
        string.Equals(Path.GetFileName(exe), "WeiLaunch.exe", StringComparison.OrdinalIgnoreCase);

    /// <summary>
    /// x64 full mode only works when Weixin is started through WeiLaunch: both IFEO
    /// hooks must point at it, and WeiLaunch.exe plus the winmd must be on disk.
    /// WinRT activation alone succeeds without them, yet the share menu stays empty.
    /// Mirrors <c>$compatHealthy</c> in Manage-CompatLayer.ps1.
    /// </summary>
    internal static bool X64LaunchHooksHealthy(
        Func<string, string?> readIfeoDebugger,
        string installDir,
        string winmdPath,
        Func<string, bool>? fileExists = null)
    {
        fileExists ??= File.Exists;
        try
        {
            foreach (var image in HookedImages)
            {
                if (!IsCompatLayerDebugger(readIfeoDebugger(image)))
                    return false;
            }
            return fileExists(Path.Combine(installDir, "WeiLaunch.exe")) && fileExists(winmdPath);
        }
        catch
        {
            return false;
        }
    }

    private static bool CurrentX64LaunchHooksHealthy() =>
        X64LaunchHooksHealthy(
            ReadIfeoDebuggerFromRegistry,
            InstallDir,
            Path.Combine(Environment.SystemDirectory, "WinMetadata",
                $"{NamespacePrefix}.TransferTargetWatcher.winmd"));

    /// <summary>
    /// Security suites known to block IFEO <c>Debugger</c> writes ("映像劫持" protection),
    /// keyed by process name without extension.
    /// </summary>
    private static readonly (string Process, string Name)[] KnownSecuritySoftware =
    [
        ("HipsDaemon", "火绒"),
        ("HipsTray", "火绒"),
        ("usysdiag", "火绒"),
        ("ZhuDongFangYu", "360"),
        ("360Tray", "360"),
        ("360sd", "360"),
        ("QQPCRTP", "腾讯电脑管家"),
        ("QQPCTray", "腾讯电脑管家"),
        ("kxescore", "金山毒霸"),
        ("kxetray", "金山毒霸"),
    ];

    /// <summary>Friendly names of running security suites that may block IFEO writes.</summary>
    public static IReadOnlyList<string> DetectSecuritySoftware() =>
        DetectSecuritySoftware(name =>
        {
            var procs = Process.GetProcessesByName(name);
            foreach (var p in procs) p.Dispose();
            return procs.Length > 0;
        });

    internal static IReadOnlyList<string> DetectSecuritySoftware(Func<string, bool> isRunning)
    {
        var found = new List<string>();
        foreach (var (process, name) in KnownSecuritySoftware)
        {
            try
            {
                if (!found.Contains(name) && isRunning(process))
                    found.Add(name);
            }
            catch
            {
                // Access denied on a protected process → just skip it.
            }
        }
        return found;
    }

    /// <summary>
    /// User-facing explanation for an x64 compat layer whose Weixin launch hooks are
    /// missing — typically an IFEO write blocked by a security suite.
    /// </summary>
    public static string DescribeLaunchHooksMissing(CompatLayerAssessment assessment)
    {
        var lead = L10n.Text("兼容层没有装完整：微信的启动接管（注册表「映像劫持」项）没有写进系统，微信「转发到其他应用」里不会出现微信流。");
        var software = assessment.SecuritySoftware is { Count: > 0 } list ? string.Join("、", list) : null;
        var advice = software is not null
            ? L10n.Format($"这一步很可能被「{software}」拦截了。请在{software}里允许本次修改（或暂时关闭它的系统防护），再点「离线一键修复」，然后从托盘彻底退出微信并重新打开。")
            : L10n.Text("常见原因是安全软件拦截了这次修改。请允许修改（或暂时关闭安全软件的系统防护），再点「离线一键修复」，然后从托盘彻底退出微信并重新打开。");
        return lead + advice;
    }

    /// <summary>Whether a WinRT class DllPath points at the layer's shim.</summary>
    public static bool IsCompatLayerDllPath(string? dllPath) =>
        dllPath is not null &&
        string.Equals(Path.GetFileName(dllPath), "TransferTargetShim.dll", StringComparison.OrdinalIgnoreCase);

    /// <summary>The exe token of a Debugger command line: quoted path, unquoted .exe path, or first word, env-vars expanded.</summary>
    private static string? ExecutableOf(string? commandLine)
    {
        if (string.IsNullOrWhiteSpace(commandLine))
            return null;
        var trimmed = commandLine.Trim();
        if (trimmed.StartsWith('"') && trimmed.IndexOf('"', 1) is > 1 and var end)
            return Environment.ExpandEnvironmentVariables(trimmed[1..end]);
        var searchStart = 0;
        while (searchStart < trimmed.Length)
        {
            var exeIndex = trimmed.IndexOf(".exe", searchStart, StringComparison.OrdinalIgnoreCase);
            if (exeIndex < 0)
                break;
            var afterExe = exeIndex + 4;
            if (afterExe == trimmed.Length || char.IsWhiteSpace(trimmed[afterExe]))
                return Environment.ExpandEnvironmentVariables(trimmed[..afterExe]);
            searchStart = afterExe;
        }
        return Environment.ExpandEnvironmentVariables(trimmed.Split(' ', 2)[0]);
    }

    /// <summary>
    /// Fallback external docs for the compat layer — only surfaced when the
    /// bundled <c>compat\</c> payload is unexpectedly missing from the install directory.
    /// </summary>
    public const string DocsUrl =
        "https://my.feishu.cn/docx/O8Dmd5fU2o0PWCxOTDycrx4fn9f";

    /// <summary>
    /// Evidence of a compat-layer presence, or null when nothing is found.
    /// Checks <c>C:\Program Files\TransferTargetShim</c>, legacy 1.0.8 binaries under
    /// <c>C:\TTShim</c> (ignoring empty/log-only <c>C:\TTShim</c>), IFEO hooks, and
    /// WinRT <c>ActivatableClassId</c> entries.
    /// </summary>
    public static string? FindCompatEvidence() =>
        FindCompatEvidence(
            InstallDir,
            LegacyWorkDir,
            ReadIfeoDebuggerFromRegistry,
            ReadWinRtDllPathFromRegistry);

    /// <summary>Testable overload accepting custom paths and registry readers.</summary>
    internal static string? FindCompatEvidence(
        string? installDir,
        string? legacyWorkDir,
        Func<string, string?>? readIfeoDebugger = null,
        Func<string, string?>? readWinRtDllPath = null)
    {
        if (!string.IsNullOrWhiteSpace(installDir) && Directory.Exists(installDir))
            return installDir;

        if (!string.IsNullOrWhiteSpace(legacyWorkDir))
        {
            foreach (var binary in LegacyBinaryFiles)
            {
                var candidate = Path.Combine(legacyWorkDir, binary);
                if (File.Exists(candidate))
                    return candidate;
            }
        }

        try
        {
            if (readIfeoDebugger is not null)
            {
                foreach (var image in HookedImages)
                {
                    if (IsCompatLayerDebugger(readIfeoDebugger(image)))
                        return $"IFEO {image}";
                }
            }

            if (readWinRtDllPath is not null)
            {
                foreach (var name in RegisteredClasses)
                {
                    if (IsCompatLayerDllPath(readWinRtDllPath($"{NamespacePrefix}.{name}")))
                        return $"{NamespacePrefix}.{name}";
                }
            }
        }
        catch
        {
            // Registry unreadable → stay silent rather than nag on a guess.
        }

        return null;
    }

    private static string? ReadIfeoDebuggerFromRegistry(string imageName)
    {
        using var key = Registry.LocalMachine.OpenSubKey($@"{IfeoRoot}\{imageName}");
        return key?.GetValue("Debugger") as string;
    }

    private static string? ReadWinRtDllPathFromRegistry(string activatableClassId)
    {
        using var key = Registry.LocalMachine.OpenSubKey($@"{ClassRoot}\{activatableClassId}");
        return key?.GetValue("DllPath") as string;
    }

    /// <summary>
    /// Timestamp when the compat layer was installed (from install-state.json or DLL mtime,
    /// including legacy 1.0.8 deployment in <c>C:\TTShim</c>), or null when not installed.
    /// </summary>
    public static DateTimeOffset? ReadCompatInstalledTimestamp() =>
        ReadCompatInstalledTimestamp(InstallDir, LegacyWorkDir);

    internal static DateTimeOffset? ReadCompatInstalledTimestamp(string? installDir, string? legacyWorkDir)
    {
        try
        {
            if (!string.IsNullOrWhiteSpace(installDir))
            {
                var statePath = Path.Combine(installDir, "install-state.json");
                if (File.Exists(statePath))
                    return new DateTimeOffset(File.GetLastWriteTimeUtc(statePath), TimeSpan.Zero);
                var dllPath = Path.Combine(installDir, "TransferTargetShim.dll");
                if (File.Exists(dllPath))
                    return new DateTimeOffset(File.GetLastWriteTimeUtc(dllPath), TimeSpan.Zero);
            }

            if (!string.IsNullOrWhiteSpace(legacyWorkDir))
            {
                var legacyDllPath = Path.Combine(legacyWorkDir, "TransferTargetShim.dll");
                if (File.Exists(legacyDllPath))
                    return new DateTimeOffset(File.GetLastWriteTimeUtc(legacyDllPath), TimeSpan.Zero);
            }
        }
        catch { }
        return null;
    }

    /// <summary>
    /// Locates the bundled <c>&lt;AppBaseDir&gt;\compat</c> payload and validates
    /// that all required runtime binaries and scripts are present for offline actions.
    /// </summary>
    public static BundledCompatPayload FindBundledCompatPayload(string? appBaseDirectory = null)
    {
        var baseDir = TrimTrailingSeparators(
            string.IsNullOrWhiteSpace(appBaseDirectory) ? AppContext.BaseDirectory : appBaseDirectory);
        var root = Path.Combine(baseDir, BundledCompatDirName);

        string? Existing(string fileName)
        {
            var full = Path.Combine(root, fileName);
            return File.Exists(full) ? full : null;
        }

        var manage = Existing(ManageScriptName);
        var install = Existing(InstallScriptName);
        var uninstall = Existing(UninstallScriptName);

        var missing = new List<string>();
        foreach (var file in RequiredCorePayloadFiles)
        {
            if (Existing(file) is null)
                missing.Add(file);
        }

        if (install is null)
            missing.Add(InstallScriptName);
        if (uninstall is null)
            missing.Add(UninstallScriptName);

        var isComplete = missing.Count == 0;
        return new BundledCompatPayload(
            RootDirectory: root,
            ManageScriptPath: manage,
            InstallScriptPath: install,
            UninstallScriptPath: uninstall,
            MissingFiles: missing,
            IsComplete: isComplete);
    }

    /// <summary>
    /// Builds safely quoted PowerShell arguments for an offline compat-layer action.
    /// Prefers <c>Manage-CompatLayer.ps1</c>, falling back to <c>Install-CompatLayer.ps1</c>
    /// or <c>Uninstall-CompatLayer.ps1</c> if the unified manager script is absent.
    /// </summary>
    public static string? BuildCompatActionArguments(
        CompatLayerAction action,
        BundledCompatPayload payload,
        string? installDir = null,
        bool silent = true,
        bool force = false)
    {
        ArgumentNullException.ThrowIfNull(payload);

        var normalizedInstallDir = string.IsNullOrWhiteSpace(installDir)
            ? null
            : TrimTrailingSeparators(installDir);

        if (action is CompatLayerAction.Install or CompatLayerAction.Repair)
        {
            if (!payload.IsComplete)
                return null;

            if (payload.ManageScriptPath is not null)
            {
                var actionArg = action == CompatLayerAction.Repair ? "Repair" : "Install";
                var sb = new StringBuilder();
                sb.Append("-NoProfile -ExecutionPolicy Bypass -File ");
                sb.Append(QuoteCommandLineArg(payload.ManageScriptPath));
                sb.Append(" -Action ");
                sb.Append(actionArg);
                if (silent)
                    sb.Append(" -Silent");
                if (force)
                    sb.Append(" -Force");
                if (normalizedInstallDir is not null)
                {
                    sb.Append(" -InstallDir ");
                    sb.Append(QuoteCommandLineArg(normalizedInstallDir));
                }
                return sb.ToString();
            }

            if (payload.InstallScriptPath is not null)
            {
                var sb = new StringBuilder();
                sb.Append("-NoProfile -ExecutionPolicy Bypass -File ");
                sb.Append(QuoteCommandLineArg(payload.InstallScriptPath));
                if (force)
                    sb.Append(" -Force");
                if (normalizedInstallDir is not null)
                {
                    sb.Append(" -InstallDir ");
                    sb.Append(QuoteCommandLineArg(normalizedInstallDir));
                }
                return sb.ToString();
            }

            return null;
        }

        // CompatLayerAction.Uninstall
        if (payload.ManageScriptPath is not null)
        {
            var sb = new StringBuilder();
            sb.Append("-NoProfile -ExecutionPolicy Bypass -File ");
            sb.Append(QuoteCommandLineArg(payload.ManageScriptPath));
            sb.Append(" -Action Uninstall");
            if (silent)
                sb.Append(" -Silent");
            if (normalizedInstallDir is not null)
            {
                sb.Append(" -InstallDir ");
                sb.Append(QuoteCommandLineArg(normalizedInstallDir));
            }
            return sb.ToString();
        }

        if (payload.UninstallScriptPath is not null)
        {
            var sb = new StringBuilder();
            sb.Append("-NoProfile -ExecutionPolicy Bypass -File ");
            sb.Append(QuoteCommandLineArg(payload.UninstallScriptPath));
            if (normalizedInstallDir is not null)
            {
                sb.Append(" -InstallDir ");
                sb.Append(QuoteCommandLineArg(normalizedInstallDir));
            }
            return sb.ToString();
        }

        return null;
    }

    /// <summary>
    /// Resolves uninstall arguments preferring the bundled <c>compat\</c> payload
    /// and falling back to an existing <c>C:\Program Files\TransferTargetShim\Uninstall-CompatLayer.ps1</c>.
    /// </summary>
    public static string? ResolveUninstallArguments(
        string? appBaseDirectory = null,
        string? installedCompatDir = null,
        bool silent = true)
    {
        var payload = FindBundledCompatPayload(appBaseDirectory);
        var bundledArgs = BuildCompatActionArguments(
            CompatLayerAction.Uninstall,
            payload,
            installDir: null,
            silent: silent,
            force: false);
        if (bundledArgs is not null)
            return bundledArgs;

        var fallbackDir = TrimTrailingSeparators(
            string.IsNullOrWhiteSpace(installedCompatDir) ? InstallDir : installedCompatDir);
        var fallbackScript = Path.Combine(fallbackDir, UninstallScriptName);
        if (File.Exists(fallbackScript))
            return $"-NoProfile -ExecutionPolicy Bypass -File {QuoteCommandLineArg(fallbackScript)}";

        return null;
    }

    /// <summary>
    /// Quotes a single Windows command-line argument following CommandLineToArgvW
    /// rules so paths with spaces, Chinese characters, or trailing backslashes survive intact.
    /// </summary>
    internal static string QuoteCommandLineArg(string value)
    {
        var sb = new StringBuilder(value.Length + 2);
        sb.Append('"');
        var backslashes = 0;
        foreach (var ch in value)
        {
            if (ch == '\\')
            {
                backslashes++;
            }
            else if (ch == '"')
            {
                sb.Append('\\', backslashes * 2 + 1);
                sb.Append('"');
                backslashes = 0;
            }
            else
            {
                if (backslashes > 0)
                {
                    sb.Append('\\', backslashes);
                    backslashes = 0;
                }
                sb.Append(ch);
            }
        }
        if (backslashes > 0)
            sb.Append('\\', backslashes * 2);
        sb.Append('"');
        return sb.ToString();
    }

    private static string TrimTrailingSeparators(string path)
    {
        var trimmed = path.Trim();
        if (trimmed.Length <= 3 && trimmed.Length >= 2 && trimmed[1] == ':')
            return trimmed;
        return trimmed.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
    }

    /// <summary>Whether Weixin / WeChat currently has any running process.</summary>
    public static bool IsWeChatRunning()
    {
        foreach (var name in new[] { "Weixin", "WeChat" })
        {
            Process[] procs;
            try { procs = Process.GetProcessesByName(name); }
            catch { continue; }
            var found = procs.Length > 0;
            foreach (var proc in procs)
                proc.Dispose();
            if (found)
                return true;
        }
        return false;
    }

    /// <summary>
    /// Runs the bundled offline compat-layer script elevated via UAC (<c>Verb = "runas"</c>)
    /// and awaits completion asynchronously. Gracefully handles UAC cancellation without throwing.
    /// </summary>
    public static async Task<CompatActionResult> RunBundledCompatActionAsync(
        CompatLayerAction action,
        string? appBaseDirectory = null,
        string? installDir = null,
        bool silent = true,
        bool force = false,
        CancellationToken cancellationToken = default)
    {
        string? arguments;
        if (action == CompatLayerAction.Uninstall)
        {
            arguments = ResolveUninstallArguments(appBaseDirectory, installDir, silent);
        }
        else
        {
            var payload = FindBundledCompatPayload(appBaseDirectory);
            arguments = BuildCompatActionArguments(action, payload, installDir, silent, force);
        }

        if (string.IsNullOrWhiteSpace(arguments))
        {
            return new CompatActionResult(
                CompatActionOutcome.PayloadMissing,
                null,
                L10n.Text("未找到内置兼容层组件，请重新运行完整安装包或查看兼容层说明。"));
        }

        Process? proc = null;
        try
        {
            proc = Process.Start(new ProcessStartInfo
            {
                FileName = "powershell.exe",
                Arguments = arguments,
                Verb = "runas",
                UseShellExecute = true,
                WindowStyle = silent ? ProcessWindowStyle.Hidden : ProcessWindowStyle.Normal,
            });
            if (proc is null)
            {
                return new CompatActionResult(
                    CompatActionOutcome.Failed,
                    null,
                    L10n.Text("无法启动管理员 PowerShell 执行兼容层操作。"));
            }

            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            timeoutCts.CancelAfter(ActionTimeout);
            await proc.WaitForExitAsync(timeoutCts.Token);

            if (proc.ExitCode == 0)
            {
                var weChatRunning = action is CompatLayerAction.Install or CompatLayerAction.Repair
                    && IsWeChatRunning();
                var okMessage = action switch
                {
                    CompatLayerAction.Uninstall => L10n.Text("兼容层已清理卸载，若微信正在运行请重启微信以刷新面板。"),
                    CompatLayerAction.Repair when weChatRunning => L10n.Text("兼容层已修复完成；检测到微信正在运行，请彻底退出后重启微信即可看到入口。"),
                    CompatLayerAction.Install when weChatRunning => L10n.Text("兼容层已安装完成；检测到微信正在运行，请彻底退出后重启微信即可看到入口。"),
                    CompatLayerAction.Repair => L10n.Text("兼容层已修复完成，打开微信即可在「选择电脑中的应用」看到微信流。"),
                    _ => L10n.Text("兼容层已安装完成，打开微信即可在「选择电脑中的应用」看到微信流。"),
                };
                return new CompatActionResult(CompatActionOutcome.Succeeded, 0, okMessage);
            }

            if (proc.ExitCode == IfeoBlockedExitCode)
            {
                var software = DetectSecuritySoftware();
                var who = software.Count > 0 ? string.Join("、", software) : null;
                return new CompatActionResult(
                    CompatActionOutcome.Failed,
                    proc.ExitCode,
                    who is not null
                        ? L10n.Format($"修复没有完成：写入微信启动接管（映像劫持）时被「{who}」拦截。请在{who}里允许这次修改（或暂时关闭它的系统防护）后再点一次修复。")
                        : L10n.Text("修复没有完成：写入微信启动接管（映像劫持）时被拒绝，通常是安全软件拦截。请允许这次修改（或暂时关闭安全软件的系统防护）后再点一次修复。"));
            }

            return new CompatActionResult(
                CompatActionOutcome.Failed,
                proc.ExitCode,
                L10n.Format($"兼容层操作未能完成（退出码 {proc.ExitCode}），可稍后重试或导出诊断日志排查。"));
        }
        catch (Win32Exception ex) when (ex.NativeErrorCode == ErrorCancelled)
        {
            return new CompatActionResult(
                CompatActionOutcome.CanceledByUser,
                null,
                L10n.Text("已取消管理员授权，未修改系统兼容层。"));
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            return new CompatActionResult(
                CompatActionOutcome.Failed,
                null,
                L10n.Text("兼容层脚本执行超时，请稍后重新检测状态。"));
        }
        catch (Exception ex)
        {
            return new CompatActionResult(
                CompatActionOutcome.Failed,
                null,
                L10n.Format($"执行兼容层操作失败：{ex.Message}"));
        }
        finally
        {
            proc?.Dispose();
        }
    }

    /// <summary>
    /// Pure evaluation function for all OS/architecture/activation combinations.
    /// Unit-tested directly across x64, ARM64, Win10, Win11 23H2, early 24H2, 25H2,
    /// healthy compat, broken compat, and leftover scenarios.
    /// </summary>
    public static CompatLayerAssessment Evaluate(
        int build,
        int ubr,
        Architecture osArchitecture,
        bool nativeDllExists,
        int activationHResult,
        string? compatEvidence,
        bool x64LaunchHooksHealthy = true,
        IReadOnlyList<string>? securitySoftware = null)
    {
        var usableNative = OsProvidesUsableApi(build, ubr, osArchitecture, nativeDllExists);
        var activated = activationHResult == 0;
        var hasCompat = !string.IsNullOrWhiteSpace(compatEvidence);
        var launchHooksMissing = false;

        CompatLayerState state;
        if (usableNative)
        {
            state = hasCompat ? CompatLayerState.CompatLeftover : CompatLayerState.NativeReady;
        }
        else if (osArchitecture == Architecture.Arm64)
        {
            if (build < NativeApiMinBuild)
            {
                // WeChat gates on OS build before calling TransferTargetWatcher; compat layer refuses ARM64 < 26100.
                state = CompatLayerState.UnsupportedArm64Pre26100;
            }
            else if (activated)
            {
                state = hasCompat ? CompatLayerState.CompatActive : CompatLayerState.NativeReady;
            }
            else
            {
                state = hasCompat ? CompatLayerState.CompatBroken : CompatLayerState.NeedsCompatArm64;
            }
        }
        else
        {
            // x64 without usable native API (Win10, Win11 23H2, or early Win11 24H2 < 26100.7015)
            // Activation alone is not enough here: Weixin only sees the shim when it is
            // started through WeiLaunch (IFEO). Security suites often block that write.
            if (activated && hasCompat && !x64LaunchHooksHealthy)
            {
                state = CompatLayerState.CompatBroken;
                launchHooksMissing = true;
            }
            else if (activated)
            {
                state = hasCompat ? CompatLayerState.CompatActive : CompatLayerState.NativeReady;
            }
            else
            {
                state = hasCompat ? CompatLayerState.CompatBroken : CompatLayerState.NeedsCompatX64;
            }
        }

        return new CompatLayerAssessment(
            state, build, ubr, osArchitecture, nativeDllExists, activationHResult, compatEvidence,
            launchHooksMissing,
            launchHooksMissing ? securitySoftware ?? [] : null);
    }

    /// <summary>Live assessment of the current machine.</summary>
    public static CompatLayerAssessment AssessCurrentSystem()
    {
        var hooksHealthy = CurrentX64LaunchHooksHealthy();
        return Evaluate(
            ReadCurrentBuild(),
            ReadCurrentUbr(),
            RuntimeInformation.OSArchitecture,
            SystemHasNativeTransferTargetsDll(),
            ProbeWatcherActivationHResult(),
            FindCompatEvidence(),
            hooksHealthy,
            hooksHealthy ? null : DetectSecuritySoftware());
    }

    /// <summary>
    /// Leftover evidence — only meaningful once the OS provides a real API
    /// that x64 WeChat can use (x64, ≥26100.7015, and TransferTargets.dll present).
    /// On ARM64 or early 24H2 (&lt;26100.7015), the shim is the fix, never leftover.
    /// </summary>
    public static string? FindLeftover() =>
        OsProvidesUsableApi(
            ReadCurrentBuild(),
            ReadCurrentUbr(),
            RuntimeInformation.OSArchitecture,
            SystemHasNativeTransferTargetsDll())
            ? FindCompatEvidence()
            : null;

    /// <summary>
    /// The advisory banner condition, probed by capability and architecture:
    /// show the hint whenever x64 WeChat cannot activate TransferTargetWatcher
    /// (except when native API is ready or compat layer is active).
    /// </summary>
    public static bool NeedsCompatHint() => AssessCurrentSystem().NeedsAttention;

    /// <summary>
    /// Whether WinRT can activate TransferTargetWatcher right now — the same
    /// question WeChat's share path asks. Probed on an MTA thread because
    /// activation is apartment-flavored; failures of every kind mean "no".
    /// </summary>
    public static bool CanActivateWatcher() => ProbeWatcherActivationHResult() == 0;

    /// <summary>
    /// Returns the raw HRESULT from RoGetActivationFactory for TransferTargetWatcher
    /// (0 = S_OK; 0x80040154 = REGDB_E_CLASSNOTREG; 0x800700C1 = ERROR_BAD_EXE_FORMAT on ARM64;
    /// 0x8007007E = ERROR_MOD_NOT_FOUND when a shim dependency is missing).
    /// </summary>
    public static int ProbeWatcherActivationHResult()
    {
        // Task.Run: thread-pool threads are MTA, matching how WinRT components
        // are actually activated. Keeps a slow/shimmy load off the UI thread too.
        try { return Task.Run(ProbeWatcherActivationCore).GetAwaiter().GetResult(); }
        catch (Exception ex) { return ex.HResult != 0 ? ex.HResult : unchecked((int)0x80004005); }
    }

    private static int ProbeWatcherActivationCore()
    {
        const string className = "Windows.ApplicationModel.DataTransfer.TransferTargetWatcher";
        IntPtr hstr = IntPtr.Zero, factory = IntPtr.Zero;
        try
        {
            var hrStr = WindowsCreateString(className, className.Length, out hstr);
            if (hrStr != 0 || hstr == IntPtr.Zero)
                return hrStr != 0 ? hrStr : unchecked((int)0x80004005);
            var iid = IActivationFactoryIid;
            var hr = RoGetActivationFactory(hstr, ref iid, out factory);
            if (hr == 0 && factory == IntPtr.Zero)
                return unchecked((int)0x80004003);
            return hr;
        }
        catch (Exception ex)
        {
            return ex.HResult != 0 ? ex.HResult : unchecked((int)0x80004005);
        }
        finally
        {
            if (factory != IntPtr.Zero) Marshal.Release(factory);
            if (hstr != IntPtr.Zero) WindowsDeleteString(hstr);
        }
    }

    private static readonly Guid IActivationFactoryIid = new("00000035-0000-0000-C000-000000000046");

    [DllImport("combase.dll")]
    private static extern int WindowsCreateString([MarshalAs(UnmanagedType.LPWStr)] string sourceString, int length, out IntPtr hstring);
    [DllImport("combase.dll")]
    private static extern int WindowsDeleteString(IntPtr hstring);
    [DllImport("combase.dll")]
    private static extern int RoGetActivationFactory(IntPtr activatableClassId, ref Guid iid, out IntPtr factory);

    /// <summary>
    /// Interactive-launch prompt: offers 立即卸载 (UAC into the bundled compat\
    /// uninstaller, falling back to C:\Program Files\TransferTargetShim\Uninstall-CompatLayer.ps1),
    /// 稍后, or 不再提醒 (persisted). Once per process, and silent on background instances.
    /// </summary>
    public static void PromptCleanupIfLeftover(Window owner)
    {
        if (_promptShown)
            return;
        var store = new AppSettingsStore();
        var settings = store.Load();
        if (settings.CompatLayerCleanupDismissed)
            return;
        if (FindLeftover() is not { } evidence)
            return;
        _promptShown = true;

        var uninstallArgs = ResolveUninstallArguments(silent: true);
        var dismissed = false;
        if (uninstallArgs is not null)
        {
            var answer = MessageBox.Show(owner,
                L10n.Format($"检测到「选择电脑中的应用」兼容层的残留（{evidence}），而当前系统已内置该能力，残留会遮蔽系统实现。建议卸载。\n\n【是】立即卸载（会弹出管理员授权）\n【否】稍后提醒\n【取消】不再提醒"),
                L10n.Text("兼容层需要清理"),
                MessageBoxButton.YesNoCancel, MessageBoxImage.Warning);
            if (answer == MessageBoxResult.Yes)
                LaunchElevatedPowerShell(uninstallArgs);
            else if (answer == MessageBoxResult.Cancel)
                dismissed = true;
        }
        else
        {
            var answer = MessageBox.Show(owner,
                L10n.Format($"检测到「选择电脑中的应用」兼容层的残留（{evidence}），而当前系统已内置该能力，残留会遮蔽系统实现。请重新运行安装包或在「通用」设置页检查清理选项。\n\n【确定】我知道了\n【取消】不再提醒"),
                L10n.Text("兼容层需要清理"),
                MessageBoxButton.OKCancel, MessageBoxImage.Warning);
            if (answer == MessageBoxResult.Cancel)
                dismissed = true;
        }
        if (dismissed)
        {
            settings.CompatLayerCleanupDismissed = true;
            store.Save(settings);
        }
    }

    private static void LaunchElevatedPowerShell(string arguments)
    {
        try
        {
            Process.Start(new ProcessStartInfo
            {
                FileName = "powershell.exe",
                Arguments = arguments,
                Verb = "runas",
                UseShellExecute = true,
                WindowStyle = ProcessWindowStyle.Hidden,
            });
        }
        catch (Win32Exception)
        {
            // UAC declined — nothing to do; the prompt returns next launch.
        }
    }
}
