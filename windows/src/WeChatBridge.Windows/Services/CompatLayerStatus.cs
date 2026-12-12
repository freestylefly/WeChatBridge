using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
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

public sealed record CompatLayerAssessment(
    CompatLayerState State,
    int OsBuild,
    int OsUbr,
    Architecture OsArchitecture,
    bool NativeDllExists,
    int ActivationHResult,
    string? CompatEvidence)
{
    public bool CanActivateWatcher => ActivationHResult == 0;
    public bool NeedsAttention => State is CompatLayerState.NeedsCompatX64
        or CompatLayerState.NeedsCompatArm64
        or CompatLayerState.CompatBroken
        or CompatLayerState.UnsupportedArm64Pre26100;
    public bool CanInstallCompatLayer => State is CompatLayerState.NeedsCompatX64
        or CompatLayerState.NeedsCompatArm64
        or CompatLayerState.CompatBroken;
    public string FormattedBuild => OsUbr > 0 ? $"{OsBuild}.{OsUbr}" : OsBuild.ToString();
    public string FormattedHResult => $"0x{unchecked((uint)ActivationHResult):X8}";
}

/// <summary>
/// Advisory health check for the standalone Weixin compat layer
/// (windows/tools/TransferTargetShim — ships as its own zip, never through our
/// installer). The layer is only meaningful where x64 WeChat cannot reach a
/// usable TransferTargetWatcher: x64 Windows without native TransferTargets.dll
/// (Win10 / Win11 23H2 / early 24H2 &lt; 26100.7015), and ARM64 Windows ≥26100
/// (WeChat ships x64-only; the in-box TransferTargets.dll is pure ARM64, so
/// emulated activation fails with ERROR_BAD_EXE_FORMAT 0x800700C1). On ARM64
/// &lt; 26100 the compat layer is explicitly refused and must not be recommended.
/// </summary>
public static class CompatLayerStatus
{
    public const string InstallDir = @"C:\Program Files\TransferTargetShim";
    public const int NativeApiMinBuild = 26100;
    public const int NativeApiMinUbr = 7015;
    private const string CurrentVersionKey = @"SOFTWARE\Microsoft\Windows NT\CurrentVersion";
    private const string IfeoRoot = @"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options";
    private const string ClassRoot = @"SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId";
    private const string NamespacePrefix = "Windows.ApplicationModel.DataTransfer";
    private static readonly string[] HookedImages = ["Weixin.exe", "shareSender.exe"];
    private static readonly string[] RegisteredClasses =
        ["TransferTarget", "TransferTargetWatcher", "TransferTargetDiscoveryOptions"];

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

    /// <summary>Whether a WinRT class DllPath points at the layer's shim.</summary>
    public static bool IsCompatLayerDllPath(string? dllPath) =>
        dllPath is not null &&
        string.Equals(Path.GetFileName(dllPath), "TransferTargetShim.dll", StringComparison.OrdinalIgnoreCase);

    /// <summary>The exe token of a Debugger command line: quoted path or first word, env-vars expanded.</summary>
    private static string? ExecutableOf(string? commandLine)
    {
        if (string.IsNullOrWhiteSpace(commandLine))
            return null;
        var trimmed = commandLine.Trim();
        if (trimmed.StartsWith('"') && trimmed.IndexOf('"', 1) is > 1 and var end)
            return Environment.ExpandEnvironmentVariables(trimmed[1..end]);
        return Environment.ExpandEnvironmentVariables(trimmed.Split(' ', 2)[0]);
    }

    /// <summary>
    /// Docs for the pre-26100 limitation and the optional compat layer — a public
    /// Feishu doc that hosts both the disclosure and the zip download. It is
    /// deliberately separate from wherever the layer itself is built so this URL
    /// never depends on a suspended or unavailable account.
    /// </summary>
    public const string DocsUrl =
        "https://my.feishu.cn/docx/O8Dmd5fU2o0PWCxOTDycrx4fn9f";

    /// <summary>
    /// Evidence of a compat-layer presence, or null when nothing is found.
    /// WinMetadata winmd files are deliberately NOT checked: on ≥26100 the OS
    /// legitimately ships that metadata, so only artifacts that are uniquely
    /// ours (install dir, WeiLaunch hook, shim DllPath) count.
    /// </summary>
    public static string? FindCompatEvidence()
    {
        if (Directory.Exists(InstallDir))
            return InstallDir;
        try
        {
            foreach (var image in HookedImages)
            {
                using var key = Registry.LocalMachine.OpenSubKey($@"{IfeoRoot}\{image}");
                if (IsCompatLayerDebugger(key?.GetValue("Debugger") as string))
                    return $"IFEO {image}";
            }
            foreach (var name in RegisteredClasses)
            {
                using var key = Registry.LocalMachine.OpenSubKey($@"{ClassRoot}\{NamespacePrefix}.{name}");
                if (IsCompatLayerDllPath(key?.GetValue("DllPath") as string))
                    return $"{NamespacePrefix}.{name}";
            }
        }
        catch
        {
            // Registry unreadable → stay silent rather than nag on a guess.
        }
        return null;
    }

    /// <summary>
    /// Timestamp when the compat layer was installed (from install-state.json or DLL mtime),
    /// or null when not installed. Used to detect Weixin started before compat install.
    /// </summary>
    public static DateTimeOffset? ReadCompatInstalledTimestamp()
    {
        try
        {
            var statePath = Path.Combine(InstallDir, "install-state.json");
            if (File.Exists(statePath))
                return new DateTimeOffset(File.GetLastWriteTimeUtc(statePath), TimeSpan.Zero);
            var dllPath = Path.Combine(InstallDir, "TransferTargetShim.dll");
            if (File.Exists(dllPath))
                return new DateTimeOffset(File.GetLastWriteTimeUtc(dllPath), TimeSpan.Zero);
        }
        catch { }
        return null;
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
        string? compatEvidence)
    {
        var usableNative = OsProvidesUsableApi(build, ubr, osArchitecture, nativeDllExists);
        var activated = activationHResult == 0;
        var hasCompat = !string.IsNullOrWhiteSpace(compatEvidence);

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
            if (activated)
            {
                state = hasCompat ? CompatLayerState.CompatActive : CompatLayerState.NativeReady;
            }
            else
            {
                state = hasCompat ? CompatLayerState.CompatBroken : CompatLayerState.NeedsCompatX64;
            }
        }

        return new CompatLayerAssessment(
            state, build, ubr, osArchitecture, nativeDllExists, activationHResult, compatEvidence);
    }

    /// <summary>Live assessment of the current machine.</summary>
    public static CompatLayerAssessment AssessCurrentSystem() =>
        Evaluate(
            Environment.OSVersion.Version.Build,
            ReadCurrentUbr(),
            RuntimeInformation.OSArchitecture,
            SystemHasNativeTransferTargetsDll(),
            ProbeWatcherActivationHResult(),
            FindCompatEvidence());

    /// <summary>
    /// Leftover evidence — only meaningful once the OS provides a real API
    /// that x64 WeChat can use (x64, ≥26100.7015, and TransferTargets.dll present).
    /// On ARM64 or early 24H2 (&lt;26100.7015), the shim is the fix, never leftover.
    /// </summary>
    public static string? FindLeftover() =>
        OsProvidesUsableApi(
            Environment.OSVersion.Version.Build,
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
    /// Interactive-launch prompt: offers 立即卸载 (UAC into the layer's own
    /// uninstaller), 稍后, or 不再提醒 (persisted). Once per process, and
    /// silent on background instances — a share must never pop UI.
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

        var uninstaller = Path.Combine(InstallDir, "Uninstall-CompatLayer.ps1");
        var dismissed = false;
        if (File.Exists(uninstaller))
        {
            var answer = MessageBox.Show(owner,
                L10n.Format($"检测到「选择电脑中的应用」兼容层的残留（{evidence}），而当前系统已内置该能力，残留会遮蔽系统实现。建议卸载。\n\n【是】立即卸载（会弹出管理员授权）\n【否】稍后提醒\n【取消】不再提醒"),
                L10n.Text("兼容层需要清理"),
                MessageBoxButton.YesNoCancel, MessageBoxImage.Warning);
            if (answer == MessageBoxResult.Yes)
                LaunchUninstaller(uninstaller);
            else if (answer == MessageBoxResult.Cancel)
                dismissed = true;
        }
        else
        {
            var answer = MessageBox.Show(owner,
                L10n.Format($"检测到「选择电脑中的应用」兼容层的残留（{evidence}），而当前系统已内置该能力，残留会遮蔽系统实现。请用管理员 PowerShell 运行兼容层分发包中的 Uninstall-CompatLayer.ps1 卸载。\n\n【确定】我知道了\n【取消】不再提醒"),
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

    private static void LaunchUninstaller(string uninstaller)
    {
        try
        {
            Process.Start(new ProcessStartInfo
            {
                FileName = "powershell.exe",
                Arguments = $"-NoProfile -ExecutionPolicy Bypass -File \"{uninstaller}\"",
                Verb = "runas",
                UseShellExecute = true,
            });
        }
        catch (Win32Exception)
        {
            // UAC declined — nothing to do; the prompt returns next launch.
        }
    }
}
