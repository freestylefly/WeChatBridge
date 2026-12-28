using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Services;

namespace WeChatBridge.Windows.Onboarding;

public sealed record ShareHealthReport(
    bool PackageRegistered,
    string? PackageFullName,
    string? ExternalLocation,
    bool ExternalAssetsOk,
    bool CertificateChecked,
    bool CertificateTrusted,
    CompatLayerAssessment Compat,
    bool WeChatRunning,
    bool WeChatNeedsRestart,
    bool WeChatElevationMismatch,
    bool CanAttemptRepair,
    string? RepairScriptPath,
    string? MsixPath)
{
    public bool IsHealthy => PackageRegistered
        && ExternalAssetsOk
        && (!CertificateChecked || CertificateTrusted)
        && !Compat.NeedsAttention
        && !WeChatNeedsRestart
        && !WeChatElevationMismatch;

    public string Headline => BuildHeadline();
    public string Detail => BuildDetail();

    private string BuildHeadline()
    {
        if (Compat.State == CompatLayerState.UnsupportedArm64Pre26100)
            return L10n.Text("当前 ARM64 系统版本低于 24H2，微信无法枚举第三方目标");
        if (Compat.State == CompatLayerState.NeedsCompatArm64)
            return L10n.Text("ARM64 设备需安装兼容层（精简模式）才能在微信面板显示");
        if (Compat.State == CompatLayerState.CompatBroken)
            return Compat.LaunchHooksMissing
                ? L10n.Text("兼容层没有装完整，微信里还看不到入口")
                : L10n.Text("已检测到兼容层，但分享枚举组件未能加载");
        if (Compat.State == CompatLayerState.NeedsCompatX64)
            return L10n.Text("当前系统版本不支持微信分享面板枚举");
        if (!PackageRegistered)
            return L10n.Text("未检测到 Windows 分享入口");
        if (!ExternalAssetsOk)
            return L10n.Text("分享入口已注册，但安装目录文件缺失");
        if (CertificateChecked && !CertificateTrusted)
            return L10n.Text("分享入口签名证书未受信任");
        if (WeChatElevationMismatch)
            return L10n.Text("微信与微信流运行权限不一致，可能导致转发被系统拦截");
        if (WeChatNeedsRestart)
            return L10n.Text("分享入口已就绪，请彻底重启微信使其生效");
        if (Compat.State == CompatLayerState.CompatLeftover)
            return L10n.Text("Windows 分享入口已注册（检测到旧版兼容层残留）");
        return L10n.Text("Windows 分享入口已就绪");
    }

    private string BuildDetail()
    {
        var lines = new List<string>();
        switch (Compat.State)
        {
            case CompatLayerState.UnsupportedArm64Pre26100:
                lines.Add(L10n.Format($"当前为 ARM64 早期系统（Build {Compat.FormattedBuild}），微信按版本号门控不会调用分享枚举 API，兼容层也不支持此版本。请升级至 Windows 11 24H2+，或直接使用系统「右键 → 共享」转发。"));
                break;
            case CompatLayerState.NeedsCompatArm64:
                lines.Add(L10n.Format($"当前为 ARM64 Windows（Build {Compat.FormattedBuild}），系统内置 TransferTargets.dll 为纯 ARM64，x64 微信加载会报 {Compat.FormattedHResult} 而只显示 WorkBuddy。可点击下方按钮离线一键安装 ARM64 精简模式兼容层（无 IFEO 注入），或使用系统「共享」面板。"));
                break;
            case CompatLayerState.CompatBroken when Compat.LaunchHooksMissing:
                lines.Add(CompatLayerStatus.DescribeLaunchHooksMissing(Compat));
                break;
            case CompatLayerState.CompatBroken:
                lines.Add(L10n.Format($"检测到兼容层（{Compat.CompatEvidence}），但 WinRT 激活仍失败（错误码 {Compat.FormattedHResult}）。常见原因：旧版兼容层残留、DLL 被安全软件隔离或系统更新覆盖了注册表。请点击下方按钮离线一键修复兼容层并彻底退出重启微信。"));
                break;
            case CompatLayerState.NeedsCompatX64:
                if (Compat.OsBuild > CompatLayerStatus.NativeApiMinBuild)
                {
                    lines.Add(L10n.Format($"当前系统（Build {Compat.FormattedBuild}）已高于 24H2，但系统目录未提供 TransferTargets.dll（部分预览版/企业版可能未随系统启用），微信「选择电脑中的应用」看不到微信流。可点击下方按钮离线一键安装内置兼容层。"));
                }
                else if (Compat.OsBuild == CompatLayerStatus.NativeApiMinBuild)
                {
                    lines.Add(L10n.Format($"当前 Windows 11 24H2（Build {Compat.FormattedBuild}）尚未包含 KB5067036（26100.7015+），系统缺少 TransferTargets.dll，微信面板只剩 WorkBuddy。可点击下方按钮离线一键安装内置兼容层，或安装 Windows 累积更新。"));
                }
                else
                {
                    lines.Add(L10n.Format($"当前系统 Build {Compat.FormattedBuild} 低于 Windows 11 24H2（26100.7015+），系统无 TransferTargetWatcher API，微信「选择电脑中的应用」看不到微信流。可点击下方按钮离线一键安装内置兼容层，或升级系统。"));
                }
                break;
            case CompatLayerState.CompatActive:
                lines.Add(L10n.Format($"已自动内置安装兼容层并生效（{Compat.CompatEvidence}，Build {Compat.FormattedBuild}）；若微信已打开，请彻底退出后重启微信即可看到入口。"));
                break;
            case CompatLayerState.CompatLeftover:
                lines.Add(L10n.Format($"当前系统（Build {Compat.FormattedBuild}）已原生支持微信「选择电脑中的应用」，检测到旧版兼容层残留（{Compat.CompatEvidence}），建议一键清理避免遮蔽系统实现。"));
                break;
            case CompatLayerState.NativeReady:
                lines.Add(L10n.Format($"当前系统（Windows {Compat.FormattedBuild}）已原生支持微信「选择电脑中的应用」，无需兼容层。"));
                break;
        }

        if (!PackageRegistered)
            lines.Add(L10n.Text("未注册 WeChatBridge.Windows.ShareTarget 稀疏包。可点击「修复分享入口」或使用安装包重新安装。"));
        else if (!ExternalAssetsOk)
            lines.Add(L10n.Format($"已注册包的外部目录（{ExternalLocation ?? "未知"}）缺少 WeChatBridge.ShareTarget.exe 或图标资产，请点击「修复分享入口」或重新安装。"));

        if (CertificateChecked && !CertificateTrusted)
            lines.Add(L10n.Text("应用签名证书不在受信任人（TrustedPeople）存储区，请以管理员身份重新运行安装包以信任证书。"));

        if (WeChatElevationMismatch)
            lines.Add(L10n.Text("检测到微信与微信流一个以管理员运行、一个以普通用户运行（UIPI 隔离会拦截分享/粘贴）。请统一以普通用户身份运行两者。"));

        if (WeChatNeedsRestart)
            lines.Add(L10n.Text("检测到微信在分享入口注册或兼容层安装前就已启动（可能最小化在系统托盘），请右键托盘图标彻底退出微信后再重新打开。"));
        else if (IsHealthy)
            lines.Add(L10n.Text("分享包注册、外部资产与系统枚举能力均正常。若微信内暂未刷新，请彻底退出托盘中的微信后重开。"));

        return string.Join("\n", lines);
    }
}

public sealed record ShareRepairResult(bool Succeeded, string Message);

internal static class ShareRegistrationProbe
{
    public const string PackageName = "WeChatBridge.Windows.ShareTarget";

    public static Task<bool> CheckAsync() => Task.Run(() =>
    {
        try
        {
            var manager = new global::Windows.Management.Deployment.PackageManager();
            return manager.FindPackagesForUser("")
                .Any(package => package.Id.Name == PackageName
                    && package.Status.VerifyIsOK());
        }
        catch { return false; }
    });

    public static Task<ShareHealthReport> DiagnoseAsync() => Task.Run(DiagnoseCore);

    private static ShareHealthReport DiagnoseCore()
    {
        bool registered = false;
        string? fullName = null;
        string? externalLocation = null;
        bool externalAssetsOk = false;

        try
        {
            var manager = new global::Windows.Management.Deployment.PackageManager();
            var pkg = manager.FindPackagesForUser("")
                .FirstOrDefault(p => p.Id.Name == PackageName && p.Status.VerifyIsOK());
            if (pkg is not null)
            {
                registered = true;
                fullName = pkg.Id.FullName;
                try { externalLocation = pkg.EffectiveExternalPath; } catch { }
                if (string.IsNullOrWhiteSpace(externalLocation))
                {
                    try { externalLocation = pkg.InstalledPath; } catch { }
                }
                externalAssetsOk = VerifyExternalAssets(externalLocation);
            }
        }
        catch { }

        var appDir = ResolveAppDirectory(externalLocation);
        var (certChecked, certTrusted) = CheckCertificateTrust(appDir);
        var compat = CompatLayerStatus.AssessCurrentSystem();

        var msixPath = Path.Combine(appDir, "WeChatBridge.ShareTarget.msix");
        var repairScript = FindRepairScript(appDir);
        var canRepair = File.Exists(msixPath) && !string.IsNullOrWhiteSpace(repairScript);

        var referenceTimestamp = GetLatestInstallOrCompatTimestamp(appDir, msixPath);
        var (weChatRunning, weChatNeedsRestart, elevationMismatch) = InspectWeChatProcesses(referenceTimestamp);

        return new ShareHealthReport(
            PackageRegistered: registered,
            PackageFullName: fullName,
            ExternalLocation: externalLocation,
            ExternalAssetsOk: externalAssetsOk,
            CertificateChecked: certChecked,
            CertificateTrusted: certTrusted,
            Compat: compat,
            WeChatRunning: weChatRunning,
            WeChatNeedsRestart: weChatNeedsRestart,
            WeChatElevationMismatch: elevationMismatch,
            CanAttemptRepair: canRepair,
            RepairScriptPath: repairScript,
            MsixPath: File.Exists(msixPath) ? msixPath : null);
    }

    internal static bool VerifyExternalAssets(string? directory)
    {
        if (string.IsNullOrWhiteSpace(directory) || !Directory.Exists(directory))
            return false;
        var helper = File.Exists(Path.Combine(directory, "WeChatBridge.ShareTarget.exe"))
            || File.Exists(Path.Combine(directory, "share-target", "WeChatBridge.ShareTarget.exe"));
        var logo = File.Exists(Path.Combine(directory, "Assets", "Square44x44Logo.png"));
        return helper && logo;
    }

    private static string ResolveAppDirectory(string? externalLocation)
    {
        if (!string.IsNullOrWhiteSpace(externalLocation) && Directory.Exists(externalLocation))
            return externalLocation;
        var baseDir = AppContext.BaseDirectory.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        if (Directory.Exists(baseDir))
            return baseDir;
        return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "WeChatBridge", "App");
    }

    private static string? FindRepairScript(string appDir)
    {
        foreach (var candidate in new[]
        {
            Path.Combine(appDir, "Register-ShareTarget.ps1"),
            Path.Combine(appDir, "scripts", "Register-ShareTarget.ps1"),
            Path.Combine(AppContext.BaseDirectory, "Register-ShareTarget.ps1"),
        })
        {
            if (File.Exists(candidate))
                return candidate;
        }
        return null;
    }

    private static (bool Checked, bool Trusted) CheckCertificateTrust(string appDir)
    {
        try
        {
            var cerPath = Path.Combine(appDir, "certs", "WeChatBridge.Windows.Dev.cer");
            if (!File.Exists(cerPath))
                return (false, true);
            using var cert = X509CertificateLoader.LoadCertificateFromFile(cerPath);
            var thumb = cert.Thumbprint;
            if (string.IsNullOrWhiteSpace(thumb))
                return (false, true);
            return (true, StoreHasThumbprint(StoreLocation.LocalMachine, thumb)
                || StoreHasThumbprint(StoreLocation.CurrentUser, thumb));
        }
        catch
        {
            return (false, true);
        }
    }

    private static bool StoreHasThumbprint(StoreLocation location, string thumbprint)
    {
        try
        {
            using var store = new X509Store(StoreName.TrustedPeople, location);
            store.Open(OpenFlags.ReadOnly);
            return store.Certificates.Find(X509FindType.FindByThumbprint, thumbprint, validOnly: false).Count > 0;
        }
        catch
        {
            return false;
        }
    }

    private static DateTimeOffset? GetLatestInstallOrCompatTimestamp(string appDir, string msixPath)
    {
        DateTimeOffset? latest = CompatLayerStatus.ReadCompatInstalledTimestamp();
        try
        {
            if (File.Exists(msixPath))
            {
                var msixTime = new DateTimeOffset(File.GetLastWriteTimeUtc(msixPath), TimeSpan.Zero);
                if (latest is null || msixTime > latest.Value)
                    latest = msixTime;
            }
            else if (Directory.Exists(appDir))
            {
                var exe = Path.Combine(appDir, "WeChatBridge.ShareTarget.exe");
                if (File.Exists(exe))
                {
                    var exeTime = new DateTimeOffset(File.GetLastWriteTimeUtc(exe), TimeSpan.Zero);
                    if (latest is null || exeTime > latest.Value)
                        latest = exeTime;
                }
            }
        }
        catch { }
        return latest;
    }

    private static (bool Running, bool NeedsRestart, bool ElevationMismatch) InspectWeChatProcesses(DateTimeOffset? referenceTimestamp)
    {
        bool running = false;
        bool needsRestart = false;
        bool mismatch = false;
        bool? selfElevated = IsProcessElevated(Environment.ProcessId);

        foreach (var name in new[] { "Weixin", "WeChat" })
        {
            Process[] procs;
            try { procs = Process.GetProcessesByName(name); }
            catch { continue; }
            foreach (var proc in procs)
            {
                using (proc)
                {
                    running = true;
                    try
                    {
                        if (referenceTimestamp is not null)
                        {
                            var startUtc = new DateTimeOffset(proc.StartTime.ToUniversalTime(), TimeSpan.Zero);
                            if (startUtc < referenceTimestamp.Value.AddSeconds(-5))
                                needsRestart = true;
                        }
                    }
                    catch { }

                    var targetElevated = IsProcessElevated(proc.Id);
                    if (selfElevated.HasValue && targetElevated.HasValue && selfElevated.Value != targetElevated.Value)
                        mismatch = true;
                }
            }
        }
        return (running, needsRestart, mismatch);
    }

    public static async Task<ShareRepairResult> TryRepairRegistrationAsync(ShareHealthReport report)
    {
        if (string.IsNullOrWhiteSpace(report.MsixPath) || !File.Exists(report.MsixPath))
            return new ShareRepairResult(false, L10n.Text("未找到 WeChatBridge.ShareTarget.msix，请重新运行完整安装包。"));

        var externalRoot = Path.GetDirectoryName(report.MsixPath)!;
        var args = !string.IsNullOrWhiteSpace(report.RepairScriptPath) && File.Exists(report.RepairScriptPath)
            ? $"-NoProfile -ExecutionPolicy Bypass -File \"{report.RepairScriptPath}\" -InstallRoot \"{externalRoot}\""
            : $"-NoProfile -ExecutionPolicy Bypass -Command \"$ErrorActionPreference='Stop'; Add-AppxPackage -Path '{report.MsixPath.Replace("'", "''")}' -ExternalLocation '{externalRoot.Replace("'", "''")}' -ForceApplicationShutdown\"";

        try
        {
            using var proc = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = "powershell.exe",
                    Arguments = args,
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                }
            };
            proc.Start();
            var stdoutTask = proc.StandardOutput.ReadToEndAsync();
            var stderrTask = proc.StandardError.ReadToEndAsync();
            using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(30));
            await proc.WaitForExitAsync(cts.Token);
            var stderr = (await stderrTask).Trim();
            var stdout = (await stdoutTask).Trim();
            if (proc.ExitCode == 0)
                return new ShareRepairResult(true, L10n.Text("分享入口已重新注册，请彻底退出托盘中的微信并重新打开。"));
            var detail = !string.IsNullOrWhiteSpace(stderr) ? stderr : stdout;
            if (detail.Length > 260) detail = detail[..260] + "…";
            return new ShareRepairResult(false, L10n.Format($"重新注册失败（退出码 {proc.ExitCode}）：{detail}"));
        }
        catch (Exception ex)
        {
            return new ShareRepairResult(false, L10n.Format($"重新注册出错：{ex.Message}"));
        }
    }

    public static string ExportDiagnosticsReport(ShareHealthReport report)
    {
        var dir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "WeChatBridge", "Logs", "Diagnostics");
        Directory.CreateDirectory(dir);
        var file = Path.Combine(dir, $"share-diagnostics-{DateTime.Now:yyyyMMdd-HHmmss}.txt");
        var userProfile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        string Redact(string? s) => string.IsNullOrEmpty(s) ? "" : s.Replace(userProfile, "%USERPROFILE%", StringComparison.OrdinalIgnoreCase);

        var sb = new StringBuilder();
        sb.AppendLine("=== WeChatBridge Share Diagnostics ===");
        sb.AppendLine($"CollectedUtc: {DateTimeOffset.UtcNow:O}");
        sb.AppendLine($"OS: Windows {report.Compat.FormattedBuild} Arch={report.Compat.OsArchitecture} ProcessArch={RuntimeInformation.ProcessArchitecture}");
        sb.AppendLine($"NativeTransferTargetsDll: {report.Compat.NativeDllExists}");
        sb.AppendLine($"WatcherActivationHR: {report.Compat.FormattedHResult} (CanActivate={report.Compat.CanActivateWatcher})");
        var bundled = CompatLayerStatus.FindBundledCompatPayload();
        sb.AppendLine($"CompatState: {report.Compat.State} Evidence={Redact(report.Compat.CompatEvidence)}");
        sb.AppendLine($"LaunchHooksMissing: {report.Compat.LaunchHooksMissing} SecuritySoftware={(report.Compat.SecuritySoftware is { Count: > 0 } sw ? string.Join(",", sw) : "none")}");
        sb.AppendLine($"BundledCompatPayload: Complete={bundled.IsComplete} Root={Redact(bundled.RootDirectory)} Missing={(bundled.MissingFiles.Count == 0 ? "none" : string.Join(",", bundled.MissingFiles))}");
        sb.AppendLine($"PackageRegistered: {report.PackageRegistered} FullName={report.PackageFullName}");
        sb.AppendLine($"ExternalLocation: {Redact(report.ExternalLocation)} AssetsOk={report.ExternalAssetsOk}");
        sb.AppendLine($"CertificateChecked: {report.CertificateChecked} Trusted={report.CertificateTrusted}");
        sb.AppendLine($"WeChatRunning: {report.WeChatRunning} NeedsRestart={report.WeChatNeedsRestart} ElevationMismatch={report.WeChatElevationMismatch}");
        sb.AppendLine($"Headline: {report.Headline}");
        sb.AppendLine($"Detail: {report.Detail}");

        foreach (var logPath in new[] { @"C:\TTShim\shim.log", @"C:\TTShim\weilaunch.log" })
        {
            if (!File.Exists(logPath)) continue;
            sb.AppendLine();
            sb.AppendLine($"=== Tail of {logPath} ===");
            try
            {
                foreach (var line in File.ReadLines(logPath).TakeLast(40))
                    sb.AppendLine(Redact(line));
            }
            catch (Exception ex)
            {
                sb.AppendLine($"(read error: {ex.Message})");
            }
        }

        File.WriteAllText(file, sb.ToString(), new UTF8Encoding(encoderShouldEmitUTF8Identifier: false));
        return file;
    }

    private static bool? IsProcessElevated(int pid)
    {
        IntPtr process = OpenProcess(0x1000, false, pid);
        if (process == IntPtr.Zero) return null;
        IntPtr token = IntPtr.Zero;
        try
        {
            if (!OpenProcessToken(process, 8, out token)) return null;
            return GetTokenInformation(token, 20, out int value, 4, out _) ? value != 0 : null;
        }
        finally
        {
            if (token != IntPtr.Zero) CloseHandle(token);
            CloseHandle(process);
        }
    }

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr OpenProcess(uint access, bool inherit, int pid);
    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool OpenProcessToken(IntPtr process, uint access, out IntPtr token);
    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool GetTokenInformation(IntPtr token, int infoClass, out int value, int size, out int length);
    [DllImport("kernel32.dll")]
    private static extern bool CloseHandle(IntPtr handle);
}
