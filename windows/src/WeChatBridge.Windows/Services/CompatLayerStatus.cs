using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using Microsoft.Win32;
using WeChatBridge.Windows.Core;

namespace WeChatBridge.Windows.Services;

/// <summary>
/// Advisory health check for the standalone Weixin compat layer
/// (windows/tools/TransferTargetShim — ships as its own zip, never through our
/// installer). The layer is only meaningful where x64 WeChat cannot reach a
/// usable TransferTargetWatcher: x64 Windows below build 26100, and ARM64
/// Windows of any build (WeChat ships x64-only; the in-box
/// TransferTargets.dll is pure ARM64, so emulated activation fails with
/// ERROR_BAD_EXE_FORMAT). On x64 ≥26100 a real implementation exists and the
/// layer must come off, because our machine-wide class registration shadows
/// Microsoft's. We only detect and point — the uninstall itself stays with
/// the layer's own script, so this app never needs admin rights for it.
/// </summary>
public static class CompatLayerStatus
{
    public const string InstallDir = @"C:\Program Files\TransferTargetShim";
    private const string IfeoRoot = @"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options";
    private const string ClassRoot = @"SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId";
    private const string NamespacePrefix = "Windows.ApplicationModel.DataTransfer";
    private static readonly string[] HookedImages = ["Weixin.exe", "shareSender.exe"];
    private static readonly string[] RegisteredClasses =
        ["TransferTarget", "TransferTargetWatcher", "TransferTargetDiscoveryOptions"];

    private static bool _promptShown;

    public static bool OsProvidesRealApi(int build) => build >= 26100;

    /// <summary>
    /// Whether the OS-native API can actually be used by x64 WeChat — true on
    /// x64 ≥26100 only. On ARM64 the OS ships a pure-ARM64 TransferTargets.dll:
    /// emulated x64 processes get ERROR_BAD_EXE_FORMAT on activation, so a
    /// registered shim is the fix there, not a leftover to purge.
    /// </summary>
    public static bool OsProvidesUsableApi(int build) =>
        OsProvidesRealApi(build) && RuntimeInformation.OSArchitecture == Architecture.X64;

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
    /// Leftover evidence — only meaningful once the OS provides a real API
    /// that x64 WeChat can use. On ARM64 the shim is the fix, never leftover.
    /// </summary>
    public static string? FindLeftover() =>
        OsProvidesUsableApi(Environment.OSVersion.Version.Build) ? FindCompatEvidence() : null;

    /// <summary>
    /// The advisory banner condition, probed by capability rather than version
    /// sniffing: show the hint exactly when the OS cannot activate
    /// TransferTargetWatcher. That single probe covers every case that matters —
    /// no API below 26100 (no layer) -> fails; compat layer installed -> its
    /// ActivatableClassId registration makes it succeed; a future backported
    /// build -> succeeds without us having to know the build number.
    /// </summary>
    public static bool NeedsCompatHint() => !CanActivateWatcher();

    /// <summary>
    /// Whether WinRT can activate TransferTargetWatcher right now — the same
    /// question WeChat's share path asks. Probed on an MTA thread because
    /// activation is apartment-flavored; failures of every kind mean "no".
    /// </summary>
    public static bool CanActivateWatcher()
    {
        // Task.Run: thread-pool threads are MTA, matching how WinRT components
        // are actually activated. Keeps a slow/shimmy load off the UI thread too.
        try { return Task.Run(ProbeWatcherActivation).GetAwaiter().GetResult(); }
        catch { return false; }
    }

    private static bool ProbeWatcherActivation()
    {
        const string className = "Windows.ApplicationModel.DataTransfer.TransferTargetWatcher";
        IntPtr hstr = IntPtr.Zero, factory = IntPtr.Zero;
        try
        {
            if (WindowsCreateString(className, className.Length, out hstr) != 0 || hstr == IntPtr.Zero)
                return false;
            var iid = IActivationFactoryIid;
            return RoGetActivationFactory(hstr, ref iid, out factory) == 0 && factory != IntPtr.Zero;
        }
        catch { return false; }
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
