using System.IO;
using System.Runtime.InteropServices;
using WeChatBridge.Windows.Onboarding;
using WeChatBridge.Windows.Services;

namespace WeChatBridge.Windows.AppTests;

public sealed class CompatLayerStatusTests
{
    private static readonly string[] AllUnifiedPayloadFiles =
    [
        CompatLayerStatus.ManageScriptName,
        CompatLayerStatus.InstallScriptName,
        CompatLayerStatus.UninstallScriptName,
        "TransferTargetShim.dll",
        "WeiLaunch.exe",
        "shim.ps1",
        "Windows.ApplicationModel.DataTransfer.winmd",
    ];

    private static string CreateTempDir(string prefix)
    {
        var dir = Path.Combine(Path.GetTempPath(), prefix + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        return dir;
    }

    private static void WriteFiles(string dir, IEnumerable<string> fileNames)
    {
        Directory.CreateDirectory(dir);
        foreach (var name in fileNames)
            File.WriteAllText(Path.Combine(dir, name), "stub");
    }

    [Theory]
    [InlineData(19045, false)]
    [InlineData(22000, false)]
    [InlineData(22631, false)]
    [InlineData(26099, false)]
    [InlineData(26100, true)]
    [InlineData(28000, true)]
    public void OsProvidesRealApiFromBuild(int build, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.OsProvidesRealApi(build));

    [Theory]
    [InlineData(19045, 5000, false)]
    [InlineData(22631, 6199, false)]
    [InlineData(26100, 0, false)]
    [InlineData(26100, 1, false)]    // early 24H2 RTM
    [InlineData(26100, 1742, false)] // early 24H2 before KB5067036 lacks TransferTargets.dll
    [InlineData(26100, 7014, false)]
    [InlineData(26100, 7015, true)]
    [InlineData(26100, 9999, true)]
    [InlineData(26200, 0, true)]
    [InlineData(26200, 9974, true)]
    public void OsProvidesRealApiRespectsBuildAndUbr(int build, int ubr, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.OsProvidesRealApi(build, ubr));

    [Theory]
    [InlineData(26200, 9974, Architecture.X64, true, true)]
    [InlineData(26100, 7015, Architecture.X64, true, true)]
    [InlineData(26100, 7015, Architecture.X64, false, false)] // missing native DLL
    [InlineData(26100, 1, Architecture.X64, false, false)]    // early 24H2
    [InlineData(26100, 7014, Architecture.X64, true, false)]  // UBR below 7015
    [InlineData(26100, 7015, Architecture.Arm64, true, false)] // pure ARM64 DLL unusable by x64 WeChat
    [InlineData(26200, 9974, Architecture.Arm64, true, false)]
    [InlineData(22631, 6199, Architecture.Arm64, false, false)]
    [InlineData(22631, 6199, Architecture.X64, false, false)]
    [InlineData(19045, 5000, Architecture.X64, false, false)]
    public void OsProvidesUsableApiChecksArchUbrAndNativeDll(
        int build, int ubr, Architecture arch, bool nativeDllExists, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.OsProvidesUsableApi(build, ubr, arch, nativeDllExists));

    [Theory]
    // Win10 19045 x64
    [InlineData(19045, 5000, Architecture.X64, false, unchecked((int)0x80040154), null, CompatLayerState.NeedsCompatX64, true, true)]
    [InlineData(19045, 5000, Architecture.X64, false, 0, @"C:\Program Files\TransferTargetShim", CompatLayerState.CompatActive, false, false)]
    [InlineData(19045, 5000, Architecture.X64, false, unchecked((int)0x8007007E), @"C:\TTShim\TransferTargetShim.dll", CompatLayerState.CompatBroken, true, true)]
    // Win11 23H2 (22631) x64
    [InlineData(22631, 6199, Architecture.X64, false, unchecked((int)0x80040154), null, CompatLayerState.NeedsCompatX64, true, true)]
    [InlineData(22631, 6199, Architecture.X64, false, 0, @"C:\TTShim\WeiLaunch.exe", CompatLayerState.CompatActive, false, false)]
    [InlineData(22631, 6199, Architecture.X64, false, unchecked((int)0x80040154), "IFEO Weixin.exe", CompatLayerState.CompatBroken, true, true)]
    // Win11 24H2 early builds (26100.1 / 26100.7014) x64
    [InlineData(26100, 1, Architecture.X64, false, unchecked((int)0x80040154), null, CompatLayerState.NeedsCompatX64, true, true)]
    [InlineData(26100, 7014, Architecture.X64, false, unchecked((int)0x80040154), null, CompatLayerState.NeedsCompatX64, true, true)]
    [InlineData(26100, 7014, Architecture.X64, false, 0, @"C:\Program Files\TransferTargetShim", CompatLayerState.CompatActive, false, false)]
    [InlineData(26100, 7014, Architecture.X64, false, unchecked((int)0x80040154), @"C:\Program Files\TransferTargetShim", CompatLayerState.CompatBroken, true, true)]
    // Win11 24H2 native build (26100.7015) x64
    [InlineData(26100, 7015, Architecture.X64, true, 0, null, CompatLayerState.NativeReady, false, false)]
    [InlineData(26100, 7015, Architecture.X64, true, 0, @"C:\Program Files\TransferTargetShim", CompatLayerState.CompatLeftover, false, false)]
    [InlineData(26100, 7015, Architecture.X64, true, 0, @"C:\TTShim\WeiLaunch.exe", CompatLayerState.CompatLeftover, false, false)]
    [InlineData(26100, 7015, Architecture.X64, false, unchecked((int)0x80040154), null, CompatLayerState.NeedsCompatX64, true, true)]
    // Win11 25H2 (26200.9974) x64
    [InlineData(26200, 9974, Architecture.X64, true, 0, null, CompatLayerState.NativeReady, false, false)]
    [InlineData(26200, 9974, Architecture.X64, true, 0, @"C:\TTShim\TransferTargetShim.dll", CompatLayerState.CompatLeftover, false, false)]
    // ARM64 < 26100 (22631)
    [InlineData(22631, 6199, Architecture.Arm64, false, unchecked((int)0x80040154), null, CompatLayerState.UnsupportedArm64Pre26100, true, false)]
    [InlineData(22631, 6199, Architecture.Arm64, false, unchecked((int)0x80040154), @"C:\TTShim\WeiLaunch.exe", CompatLayerState.UnsupportedArm64Pre26100, true, false)]
    // ARM64 >= 26100 (26100 / 26200)
    [InlineData(26100, 7015, Architecture.Arm64, true, unchecked((int)0x800700C1), null, CompatLayerState.NeedsCompatArm64, true, true)]
    [InlineData(26100, 7015, Architecture.Arm64, true, 0, @"C:\Program Files\TransferTargetShim", CompatLayerState.CompatActive, false, false)]
    [InlineData(26100, 7015, Architecture.Arm64, true, unchecked((int)0x800700C1), @"C:\Program Files\TransferTargetShim", CompatLayerState.CompatBroken, true, true)]
    [InlineData(26200, 9974, Architecture.Arm64, true, unchecked((int)0x800700C1), null, CompatLayerState.NeedsCompatArm64, true, true)]
    [InlineData(26200, 9974, Architecture.Arm64, true, 0, @"C:\Program Files\TransferTargetShim", CompatLayerState.CompatActive, false, false)]
    public void EvaluateCoversFullOsArchitectureMatrix(
        int build,
        int ubr,
        Architecture arch,
        bool nativeDllExists,
        int activationHResult,
        string? evidence,
        CompatLayerState expectedState,
        bool expectedNeedsAttention,
        bool expectedCanInstall)
    {
        var assessment = CompatLayerStatus.Evaluate(build, ubr, arch, nativeDllExists, activationHResult, evidence);
        Assert.Equal(expectedState, assessment.State);
        Assert.Equal(expectedNeedsAttention, assessment.NeedsAttention);
        Assert.Equal(expectedCanInstall, assessment.CanInstallCompatLayer);
    }

    [Fact]
    public void EvaluateFormatsHResultAndBuild()
    {
        var broken = CompatLayerStatus.Evaluate(19045, 5000, Architecture.X64, false, unchecked((int)0x8007007E), CompatLayerStatus.InstallDir);
        Assert.Equal("0x8007007E", broken.FormattedHResult);
        Assert.Equal("19045.5000", broken.FormattedBuild);
        Assert.True(broken.HasCompatArtifacts);
        Assert.True(broken.CanUninstallCompatLayer);

        var noUbr = CompatLayerStatus.Evaluate(26200, 0, Architecture.X64, true, 0, null);
        Assert.Equal("26200", noUbr.FormattedBuild);
        Assert.False(noUbr.HasCompatArtifacts);
        Assert.False(noUbr.CanUninstallCompatLayer);
    }

    // Reproduced on Win10 19045.5487 + Huorong: WinRT classes registered (activation OK)
    // but the IFEO Debugger write was denied, so Weixin never showed the entry while
    // the app claimed the layer was active.
    [Fact]
    public void EvaluateX64WithActivationButMissingLaunchHooksIsBroken()
    {
        var huorong = new[] { "火绒" };
        var broken = CompatLayerStatus.Evaluate(
            19045, 5487, Architecture.X64, false, 0, CompatLayerStatus.InstallDir,
            x64LaunchHooksHealthy: false, securitySoftware: huorong);
        Assert.Equal(CompatLayerState.CompatBroken, broken.State);
        Assert.True(broken.LaunchHooksMissing);
        Assert.True(broken.NeedsAttention);
        Assert.True(broken.CanInstallCompatLayer);
        Assert.Equal(huorong, broken.SecuritySoftware);

        var healthy = CompatLayerStatus.Evaluate(
            19045, 5487, Architecture.X64, false, 0, CompatLayerStatus.InstallDir,
            x64LaunchHooksHealthy: true);
        Assert.Equal(CompatLayerState.CompatActive, healthy.State);
        Assert.False(healthy.LaunchHooksMissing);
        Assert.Null(healthy.SecuritySoftware);
    }

    [Theory]
    // Native-ready x64: hooks are irrelevant.
    [InlineData(26200, 9974, Architecture.X64, true, 0, null, CompatLayerState.NativeReady)]
    // ARM64 slim mode never installs IFEO hooks.
    [InlineData(26100, 7015, Architecture.Arm64, true, 0, @"C:\Program Files\TransferTargetShim", CompatLayerState.CompatActive)]
    // Nothing installed yet: still a plain install prompt.
    [InlineData(19045, 5487, Architecture.X64, false, unchecked((int)0x80040154), null, CompatLayerState.NeedsCompatX64)]
    // Activation already failing: keep the original broken reason.
    [InlineData(19045, 5487, Architecture.X64, false, unchecked((int)0x8007007E), @"C:\Program Files\TransferTargetShim", CompatLayerState.CompatBroken)]
    public void EvaluateIgnoresLaunchHooksOutsideX64CompatActivation(
        int build, int ubr, Architecture arch, bool nativeDll, int hr, string? evidence, CompatLayerState expected)
    {
        var assessment = CompatLayerStatus.Evaluate(build, ubr, arch, nativeDll, hr, evidence, x64LaunchHooksHealthy: false);
        Assert.Equal(expected, assessment.State);
        Assert.False(assessment.LaunchHooksMissing);
    }

    [Fact]
    public void X64LaunchHooksHealthyRequiresBothHooksLauncherAndWinmd()
    {
        const string installDir = @"C:\Program Files\TransferTargetShim";
        const string winmd = @"C:\Windows\System32\WinMetadata\Windows.ApplicationModel.DataTransfer.TransferTargetWatcher.winmd";
        var ours = $"\"{installDir}\\WeiLaunch.exe\"";
        Func<string, bool> allFiles = _ => true;

        Assert.True(CompatLayerStatus.X64LaunchHooksHealthy(_ => ours, installDir, winmd, allFiles));
        // Huorong case: Weixin.exe key exists but Debugger was never written.
        Assert.False(CompatLayerStatus.X64LaunchHooksHealthy(
            img => img == "Weixin.exe" ? null : ours, installDir, winmd, allFiles));
        Assert.False(CompatLayerStatus.X64LaunchHooksHealthy(
            img => img == "shareSender.exe" ? @"C:\Tools\other.exe" : ours, installDir, winmd, allFiles));
        Assert.False(CompatLayerStatus.X64LaunchHooksHealthy(
            _ => ours, installDir, winmd, p => !p.EndsWith("WeiLaunch.exe", StringComparison.OrdinalIgnoreCase)));
        Assert.False(CompatLayerStatus.X64LaunchHooksHealthy(
            _ => ours, installDir, winmd, p => !p.EndsWith(".winmd", StringComparison.OrdinalIgnoreCase)));
        Assert.False(CompatLayerStatus.X64LaunchHooksHealthy(
            _ => throw new UnauthorizedAccessException(), installDir, winmd, allFiles));
    }

    [Fact]
    public void DetectSecuritySoftwareDeduplicatesProducts()
    {
        var running = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { "HipsDaemon", "HipsTray", "360Tray" };
        Assert.Equal(new[] { "火绒", "360" }, CompatLayerStatus.DetectSecuritySoftware(running.Contains));
        Assert.Empty(CompatLayerStatus.DetectSecuritySoftware(_ => false));
        Assert.Empty(CompatLayerStatus.DetectSecuritySoftware(_ => throw new InvalidOperationException()));
    }

    [Fact]
    public void DescribeLaunchHooksMissingNamesSecuritySoftwareWhenKnown()
    {
        var withHuorong = CompatLayerStatus.Evaluate(
            19045, 5487, Architecture.X64, false, 0, CompatLayerStatus.InstallDir,
            x64LaunchHooksHealthy: false, securitySoftware: ["火绒"]);
        var text = CompatLayerStatus.DescribeLaunchHooksMissing(withHuorong);
        Assert.Contains("映像劫持", text);
        Assert.Contains("「火绒」", text);
        Assert.Contains("离线一键修复", text);

        var unknown = CompatLayerStatus.Evaluate(
            19045, 5487, Architecture.X64, false, 0, CompatLayerStatus.InstallDir,
            x64LaunchHooksHealthy: false);
        var generic = CompatLayerStatus.DescribeLaunchHooksMissing(unknown);
        Assert.Contains("安全软件", generic);
        Assert.DoesNotContain("火绒", generic);
    }

    [Fact]
    public void FindCompatEvidenceDetectsInstallDirLegacy108BinariesAndRegistryWithoutLogFalsePositives()
    {
        var tempRoot = CreateTempDir("wcb-compat-evidence-");
        try
        {
            var installDir = Path.Combine(tempRoot, "ProgramFilesShim");
            var legacyDir = Path.Combine(tempRoot, "TTShim");

            // 1. Clean machine -> null
            Assert.Null(CompatLayerStatus.FindCompatEvidence(installDir, legacyDir, _ => null, _ => null));

            // 2. Empty C:\TTShim or log-only C:\TTShim -> MUST NOT be flagged as leftover!
            Directory.CreateDirectory(legacyDir);
            Assert.Null(CompatLayerStatus.FindCompatEvidence(installDir, legacyDir, _ => null, _ => null));
            File.WriteAllText(Path.Combine(legacyDir, "shim.log"), "log line");
            File.WriteAllText(Path.Combine(legacyDir, "weilaunch.log"), "log line");
            Assert.Null(CompatLayerStatus.FindCompatEvidence(installDir, legacyDir, _ => null, _ => null));

            // 3. Legacy 1.0.8 C:\TTShim\WeiLaunch.exe -> detected
            var legacyLauncher = Path.Combine(legacyDir, "WeiLaunch.exe");
            File.WriteAllText(legacyLauncher, "stub");
            Assert.Equal(legacyLauncher, CompatLayerStatus.FindCompatEvidence(installDir, legacyDir, _ => null, _ => null));

            // 4. Legacy 1.0.8 C:\TTShim\TransferTargetShim.dll -> detected
            File.Delete(legacyLauncher);
            var legacyDll = Path.Combine(legacyDir, "TransferTargetShim.dll");
            File.WriteAllText(legacyDll, "stub");
            Assert.Equal(legacyDll, CompatLayerStatus.FindCompatEvidence(installDir, legacyDir, _ => null, _ => null));
            File.Delete(legacyDll);

            // 5. IFEO WeiLaunch.exe hook -> detected; third-party debugger ignored
            Assert.Null(CompatLayerStatus.FindCompatEvidence(
                installDir, legacyDir,
                image => image == "Weixin.exe" ? @"C:\Windows\System32\vsjitdebugger.exe" : null,
                _ => null));
            Assert.Equal("IFEO Weixin.exe", CompatLayerStatus.FindCompatEvidence(
                installDir, legacyDir,
                image => image == "Weixin.exe" ? "\"C:\\TTShim\\WeiLaunch.exe\"" : null,
                _ => null));
            Assert.Equal("IFEO shareSender.exe", CompatLayerStatus.FindCompatEvidence(
                installDir, legacyDir,
                image => image == "shareSender.exe" ? @"C:\Program Files\TransferTargetShim\WeiLaunch.exe" : null,
                _ => null));

            // 6. WinRT ActivatableClassId DllPath -> detected; OS TransferTargets.dll ignored
            Assert.Null(CompatLayerStatus.FindCompatEvidence(
                installDir, legacyDir,
                _ => null,
                _ => @"C:\Windows\System32\TransferTargets.dll"));
            Assert.Equal("Windows.ApplicationModel.DataTransfer.TransferTargetWatcher", CompatLayerStatus.FindCompatEvidence(
                installDir, legacyDir,
                _ => null,
                cls => cls.EndsWith("TransferTargetWatcher", StringComparison.Ordinal)
                    ? @"C:\TTShim\TransferTargetShim.dll"
                    : null));

            // 7. Standard install dir C:\Program Files\TransferTargetShim -> takes precedence
            Directory.CreateDirectory(installDir);
            Assert.Equal(installDir, CompatLayerStatus.FindCompatEvidence(installDir, legacyDir, _ => null, _ => null));
        }
        finally
        {
            if (Directory.Exists(tempRoot))
                Directory.Delete(tempRoot, recursive: true);
        }
    }

    [Fact]
    public void ReadCompatInstalledTimestampSupportsInstallDirAndLegacy108Fallback()
    {
        var tempRoot = CreateTempDir("wcb-compat-ts-");
        try
        {
            var installDir = Path.Combine(tempRoot, "Install");
            var legacyDir = Path.Combine(tempRoot, "TTShim");
            Directory.CreateDirectory(installDir);
            Directory.CreateDirectory(legacyDir);

            Assert.Null(CompatLayerStatus.ReadCompatInstalledTimestamp(installDir, legacyDir));

            var legacyDll = Path.Combine(legacyDir, "TransferTargetShim.dll");
            File.WriteAllText(legacyDll, "stub");
            Assert.NotNull(CompatLayerStatus.ReadCompatInstalledTimestamp(installDir, legacyDir));

            var stateJson = Path.Combine(installDir, "install-state.json");
            File.WriteAllText(stateJson, "{}");
            var expectedUtc = new DateTime(2026, 12, 13, 10, 0, 0, DateTimeKind.Utc);
            File.SetLastWriteTimeUtc(stateJson, expectedUtc);
            Assert.Equal(new DateTimeOffset(expectedUtc, TimeSpan.Zero),
                CompatLayerStatus.ReadCompatInstalledTimestamp(installDir, legacyDir));
        }
        finally
        {
            if (Directory.Exists(tempRoot))
                Directory.Delete(tempRoot, recursive: true);
        }
    }

    [Fact]
    public void FindBundledCompatPayloadValidatesCompleteMissingAndUnicodeSpacePaths()
    {
        var tempRoot = CreateTempDir("wcb-payload-");
        try
        {
            // Non-C-style path with spaces and Chinese characters
            var appDir = Path.Combine(tempRoot, "微信流 测试目录", "App v1.1.17");
            var compatDir = Path.Combine(appDir, "compat");

            // 1. Missing compat directory
            var missingAll = CompatLayerStatus.FindBundledCompatPayload(appDir);
            Assert.False(missingAll.IsComplete);
            Assert.False(missingAll.CanInstallOrRepair);
            Assert.False(missingAll.CanUninstall);
            Assert.Equal(compatDir, missingAll.RootDirectory);
            Assert.Equal(6, missingAll.MissingFiles.Count);

            // 2. Partial payload (missing TransferTargetShim.dll)
            WriteFiles(compatDir, AllUnifiedPayloadFiles.Where(f => f != "TransferTargetShim.dll"));
            var partial = CompatLayerStatus.FindBundledCompatPayload(appDir);
            Assert.False(partial.IsComplete);
            Assert.False(partial.CanInstallOrRepair);
            Assert.True(partial.CanUninstall); // Manage-CompatLayer.ps1 + Uninstall-CompatLayer.ps1 exist
            Assert.Single(partial.MissingFiles);
            Assert.Contains("TransferTargetShim.dll", partial.MissingFiles);

            // 3. Complete unified payload (all 7 files)
            File.WriteAllText(Path.Combine(compatDir, "TransferTargetShim.dll"), "stub");
            var complete = CompatLayerStatus.FindBundledCompatPayload(appDir + Path.DirectorySeparatorChar);
            Assert.True(complete.IsComplete);
            Assert.True(complete.CanInstallOrRepair);
            Assert.True(complete.CanUninstall);
            Assert.Empty(complete.MissingFiles);
            Assert.Equal(Path.Combine(compatDir, CompatLayerStatus.ManageScriptName), complete.ManageScriptPath);
            Assert.Equal(Path.Combine(compatDir, CompatLayerStatus.InstallScriptName), complete.InstallScriptPath);
            Assert.Equal(Path.Combine(compatDir, CompatLayerStatus.UninstallScriptName), complete.UninstallScriptPath);

            // 4. Complete fallback payload without Manage-CompatLayer.ps1
            File.Delete(Path.Combine(compatDir, CompatLayerStatus.ManageScriptName));
            var fallback = CompatLayerStatus.FindBundledCompatPayload(appDir);
            Assert.True(fallback.IsComplete);
            Assert.True(fallback.CanInstallOrRepair);
            Assert.True(fallback.CanUninstall);
            Assert.Null(fallback.ManageScriptPath);
            Assert.NotNull(fallback.InstallScriptPath);
            Assert.NotNull(fallback.UninstallScriptPath);
        }
        finally
        {
            if (Directory.Exists(tempRoot))
                Directory.Delete(tempRoot, recursive: true);
        }
    }

    [Fact]
    public void BuildCompatActionArgumentsQuotesUnicodeSpacePathsAndFallsBackCorrectly()
    {
        var tempRoot = CreateTempDir("wcb-args-");
        try
        {
            var appDir = Path.Combine(tempRoot, "D盘 模拟目录", "微信流 安装路径");
            var compatDir = Path.Combine(appDir, "compat");
            WriteFiles(compatDir, AllUnifiedPayloadFiles);

            var payload = CompatLayerStatus.FindBundledCompatPayload(appDir);
            Assert.True(payload.IsComplete);

            var installArgs = CompatLayerStatus.BuildCompatActionArguments(
                CompatLayerAction.Install,
                payload,
                installDir: @"D:\程序 文件\兼容层\",
                silent: true,
                force: false);
            Assert.NotNull(installArgs);
            Assert.Contains($"-File \"{Path.Combine(compatDir, CompatLayerStatus.ManageScriptName)}\"", installArgs);
            Assert.Contains("-Action Install", installArgs);
            Assert.Contains("-Silent", installArgs);
            Assert.DoesNotContain("-Force", installArgs);
            Assert.Contains("-InstallDir \"D:\\程序 文件\\兼容层\"", installArgs);

            var repairArgs = CompatLayerStatus.BuildCompatActionArguments(
                CompatLayerAction.Repair, payload, silent: true, force: true);
            Assert.NotNull(repairArgs);
            Assert.Contains("-Action Repair", repairArgs);
            Assert.Contains("-Silent", repairArgs);
            Assert.Contains("-Force", repairArgs);

            var uninstallArgs = CompatLayerStatus.BuildCompatActionArguments(
                CompatLayerAction.Uninstall, payload, silent: true);
            Assert.NotNull(uninstallArgs);
            Assert.Contains("-Action Uninstall", uninstallArgs);
            Assert.Contains("-Silent", uninstallArgs);

            // Fallback when Manage-CompatLayer.ps1 is absent
            File.Delete(Path.Combine(compatDir, CompatLayerStatus.ManageScriptName));
            var fallbackPayload = CompatLayerStatus.FindBundledCompatPayload(appDir);

            var fallbackInstall = CompatLayerStatus.BuildCompatActionArguments(
                CompatLayerAction.Install, fallbackPayload, force: true);
            Assert.NotNull(fallbackInstall);
            Assert.Contains($"-File \"{Path.Combine(compatDir, CompatLayerStatus.InstallScriptName)}\"", fallbackInstall);
            Assert.Contains("-Force", fallbackInstall);
            Assert.DoesNotContain("-Action", fallbackInstall);

            var fallbackUninstall = CompatLayerStatus.BuildCompatActionArguments(
                CompatLayerAction.Uninstall, fallbackPayload);
            Assert.NotNull(fallbackUninstall);
            Assert.Contains($"-File \"{Path.Combine(compatDir, CompatLayerStatus.UninstallScriptName)}\"", fallbackUninstall);
            Assert.DoesNotContain("-Action", fallbackUninstall);

            // Incomplete payload blocks Install/Repair but still permits Uninstall
            File.Delete(Path.Combine(compatDir, "WeiLaunch.exe"));
            var incompletePayload = CompatLayerStatus.FindBundledCompatPayload(appDir);
            Assert.Null(CompatLayerStatus.BuildCompatActionArguments(CompatLayerAction.Install, incompletePayload));
            Assert.Null(CompatLayerStatus.BuildCompatActionArguments(CompatLayerAction.Repair, incompletePayload));
            Assert.NotNull(CompatLayerStatus.BuildCompatActionArguments(CompatLayerAction.Uninstall, incompletePayload));
        }
        finally
        {
            if (Directory.Exists(tempRoot))
                Directory.Delete(tempRoot, recursive: true);
        }
    }

    [Fact]
    public void ResolveUninstallArgumentsPrefersBundledCompatThenFallsBackToInstalledUninstaller()
    {
        var tempRoot = CreateTempDir("wcb-uninstall-resolve-");
        try
        {
            var appDir = Path.Combine(tempRoot, "WeChatBridge 应用");
            var compatDir = Path.Combine(appDir, "compat");
            var installedDir = Path.Combine(tempRoot, "InstalledShim");

            // 1. Neither exists -> null
            Assert.Null(CompatLayerStatus.ResolveUninstallArguments(appDir, installedDir));

            // 2. Only installed uninstaller exists -> falls back to installed uninstaller
            WriteFiles(installedDir, [CompatLayerStatus.UninstallScriptName]);
            var fromInstalled = CompatLayerStatus.ResolveUninstallArguments(appDir, installedDir);
            Assert.NotNull(fromInstalled);
            Assert.Contains(Path.Combine(installedDir, CompatLayerStatus.UninstallScriptName), fromInstalled);

            // 3. Bundled Uninstall-CompatLayer.ps1 exists -> takes precedence over installed copy
            WriteFiles(compatDir, [CompatLayerStatus.UninstallScriptName]);
            var fromBundledUninstall = CompatLayerStatus.ResolveUninstallArguments(appDir, installedDir);
            Assert.NotNull(fromBundledUninstall);
            Assert.Contains(Path.Combine(compatDir, CompatLayerStatus.UninstallScriptName), fromBundledUninstall);

            // 4. Bundled Manage-CompatLayer.ps1 exists -> highest priority
            WriteFiles(compatDir, [CompatLayerStatus.ManageScriptName]);
            var fromBundledManage = CompatLayerStatus.ResolveUninstallArguments(appDir, installedDir, silent: true);
            Assert.NotNull(fromBundledManage);
            Assert.Contains(Path.Combine(compatDir, CompatLayerStatus.ManageScriptName), fromBundledManage);
            Assert.Contains("-Action Uninstall", fromBundledManage);
            Assert.Contains("-Silent", fromBundledManage);
        }
        finally
        {
            if (Directory.Exists(tempRoot))
                Directory.Delete(tempRoot, recursive: true);
        }
    }

    [Fact]
    public async Task RunBundledCompatActionReturnsPayloadMissingWhenCompatDirAbsent()
    {
        var emptyDir = CreateTempDir("wcb-empty-app-");
        try
        {
            var result = await CompatLayerStatus.RunBundledCompatActionAsync(
                CompatLayerAction.Install,
                appBaseDirectory: emptyDir);
            Assert.Equal(CompatActionOutcome.PayloadMissing, result.Outcome);
            Assert.False(result.Succeeded);
            Assert.Null(result.ExitCode);
        }
        finally
        {
            if (Directory.Exists(emptyDir))
                Directory.Delete(emptyDir, recursive: true);
        }
    }

    [Theory]
    [InlineData(@"D:\Apps\WeChatBridge\", "\"D:\\Apps\\WeChatBridge\\\\\"")]
    [InlineData(@"D:\中文 路径\Manage-CompatLayer.ps1", "\"D:\\中文 路径\\Manage-CompatLayer.ps1\"")]
    [InlineData(@"C:\Program Files\TransferTargetShim", "\"C:\\Program Files\\TransferTargetShim\"")]
    public void QuoteCommandLineArgEscapesSpacesUnicodeAndTrailingBackslashes(string raw, string expected) =>
        Assert.Equal(expected, CompatLayerStatus.QuoteCommandLineArg(raw));

    [Theory]
    [InlineData("\"C:\\Program Files\\TransferTargetShim\\WeiLaunch.exe\"", true)]
    [InlineData("C:\\Program Files\\TransferTargetShim\\WeiLaunch.exe", true)]
    [InlineData("C:\\TTShim\\WeiLaunch.exe", true)]
    [InlineData("C:\\TTShim\\weilaunch.exe -flag", true)] // case-insensitive, args after the path
    [InlineData("C:\\Windows\\System32\\vsjitdebugger.exe", false)]
    [InlineData("C:\\Tools\\NotWeiLaunch.exe", false)] // substring of our name is not enough
    [InlineData("C:\\WeiLaunch\\debugger.exe", false)]   // directory name must not count either
    [InlineData("%ProgramFiles%\\TransferTargetShim\\WeiLaunch.exe", true)]
    [InlineData(null, false)]
    public void DebuggerClassification(string? debugger, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.IsCompatLayerDebugger(debugger));

    [Fact]
    public void ActivationProbeMatchesHostOs()
    {
        var assessment = CompatLayerStatus.AssessCurrentSystem();
        var expected = CompatLayerStatus.OsProvidesUsableApi(
                assessment.OsBuild, assessment.OsUbr, assessment.OsArchitecture, assessment.NativeDllExists)
            || (assessment.CompatEvidence is not null && assessment.State == CompatLayerState.CompatActive);
        Assert.Equal(expected, CompatLayerStatus.CanActivateWatcher());
    }

    [Theory]
    [InlineData("C:\\Program Files\\TransferTargetShim\\TransferTargetShim.dll", true)]
    [InlineData("C:\\TTShim\\TransferTargetShim.dll", true)]
    [InlineData("C:\\Windows\\System32\\TransferTargets.dll", false)] // the real Microsoft implementation
    [InlineData(null, false)]
    public void DllPathClassification(string? dllPath, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.IsCompatLayerDllPath(dllPath));

    [Fact]
    public void ShareHealthReportExplainsSpecificFailureCauses()
    {
        var arm64Pre = new ShareHealthReport(
            PackageRegistered: true, PackageFullName: "pkg", ExternalLocation: @"D:\Apps\WeChatBridge",
            ExternalAssetsOk: true, CertificateChecked: true, CertificateTrusted: true,
            Compat: CompatLayerStatus.Evaluate(22631, 4000, Architecture.Arm64, false, unchecked((int)0x80040154), null),
            WeChatRunning: true, WeChatNeedsRestart: false, WeChatElevationMismatch: false,
            CanAttemptRepair: false, RepairScriptPath: null, MsixPath: null);
        Assert.False(arm64Pre.IsHealthy);
        Assert.Contains("ARM64", arm64Pre.Headline);
        Assert.Contains("兼容层也不支持", arm64Pre.Detail);

        var needsRestart = new ShareHealthReport(
            PackageRegistered: true, PackageFullName: "pkg", ExternalLocation: @"D:\Apps\WeChatBridge",
            ExternalAssetsOk: true, CertificateChecked: true, CertificateTrusted: true,
            Compat: CompatLayerStatus.Evaluate(26200, 9974, Architecture.X64, true, 0, null),
            WeChatRunning: true, WeChatNeedsRestart: true, WeChatElevationMismatch: false,
            CanAttemptRepair: false, RepairScriptPath: null, MsixPath: null);
        Assert.False(needsRestart.IsHealthy);
        Assert.Contains("重启微信", needsRestart.Headline);

        var brokenCompat = new ShareHealthReport(
            PackageRegistered: true, PackageFullName: "pkg", ExternalLocation: @"D:\Apps\WeChatBridge",
            ExternalAssetsOk: true, CertificateChecked: true, CertificateTrusted: true,
            Compat: CompatLayerStatus.Evaluate(19045, 5000, Architecture.X64, false, unchecked((int)0x8007007E), CompatLayerStatus.InstallDir),
            WeChatRunning: false, WeChatNeedsRestart: false, WeChatElevationMismatch: false,
            CanAttemptRepair: false, RepairScriptPath: null, MsixPath: null);
        Assert.False(brokenCompat.IsHealthy);
        Assert.Contains("0x8007007E", brokenCompat.Detail);

        var healthy = new ShareHealthReport(
            PackageRegistered: true, PackageFullName: "pkg", ExternalLocation: @"D:\Apps\WeChatBridge",
            ExternalAssetsOk: true, CertificateChecked: true, CertificateTrusted: true,
            Compat: CompatLayerStatus.Evaluate(26200, 9974, Architecture.X64, true, 0, null),
            WeChatRunning: true, WeChatNeedsRestart: false, WeChatElevationMismatch: false,
            CanAttemptRepair: false, RepairScriptPath: null, MsixPath: null);
        Assert.True(healthy.IsHealthy);
        Assert.Contains("原生支持", healthy.Detail);

        var compatActive = new ShareHealthReport(
            PackageRegistered: true, PackageFullName: "pkg", ExternalLocation: @"D:\Apps\WeChatBridge",
            ExternalAssetsOk: true, CertificateChecked: true, CertificateTrusted: true,
            Compat: CompatLayerStatus.Evaluate(22631, 6199, Architecture.X64, false, 0, CompatLayerStatus.InstallDir),
            WeChatRunning: false, WeChatNeedsRestart: false, WeChatElevationMismatch: false,
            CanAttemptRepair: false, RepairScriptPath: null, MsixPath: null);
        Assert.True(compatActive.IsHealthy);
        Assert.Contains("已自动内置安装兼容层并生效", compatActive.Detail);
    }

    [Fact]
    public void VerifyExternalAssetsHandlesNonCDriveLayoutAndMissingFiles()
    {
        var tempDir = Path.Combine(Path.GetTempPath(), "wcb-assets-" + Guid.NewGuid().ToString("N"));
        try
        {
            Directory.CreateDirectory(Path.Combine(tempDir, "Assets"));
            Assert.False(ShareRegistrationProbe.VerifyExternalAssets(tempDir));

            File.WriteAllText(Path.Combine(tempDir, "WeChatBridge.ShareTarget.exe"), "");
            Assert.False(ShareRegistrationProbe.VerifyExternalAssets(tempDir));

            File.WriteAllText(Path.Combine(tempDir, "Assets", "Square44x44Logo.png"), "");
            Assert.True(ShareRegistrationProbe.VerifyExternalAssets(tempDir));
        }
        finally
        {
            if (Directory.Exists(tempDir))
                Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public void ExportDiagnosticsReportWritesRedactedSummary()
    {
        var userProfile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        var report = new ShareHealthReport(
            PackageRegistered: true,
            PackageFullName: "WeChatBridge.Windows.ShareTarget_1.1.17.0_neutral__k2gw8zhv15c4m",
            ExternalLocation: Path.Combine(userProfile, "AppData", "Local", "WeChatBridge", "App"),
            ExternalAssetsOk: true,
            CertificateChecked: true,
            CertificateTrusted: true,
            Compat: CompatLayerStatus.Evaluate(26200, 9974, Architecture.X64, true, 0, null),
            WeChatRunning: false,
            WeChatNeedsRestart: false,
            WeChatElevationMismatch: false,
            CanAttemptRepair: false,
            RepairScriptPath: null,
            MsixPath: null);

        var file = ShareRegistrationProbe.ExportDiagnosticsReport(report);
        try
        {
            Assert.True(File.Exists(file));
            var content = File.ReadAllText(file);
            Assert.Contains("WatcherActivationHR: 0x00000000", content);
            Assert.Contains("BundledCompatPayload:", content);
            Assert.Contains("%USERPROFILE%", content);
            Assert.DoesNotContain(userProfile, content, StringComparison.OrdinalIgnoreCase);
        }
        finally
        {
            if (File.Exists(file))
                File.Delete(file);
        }
    }
}
