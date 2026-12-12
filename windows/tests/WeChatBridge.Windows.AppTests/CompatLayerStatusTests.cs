using System.IO;
using System.Runtime.InteropServices;
using WeChatBridge.Windows.Onboarding;
using WeChatBridge.Windows.Services;

namespace WeChatBridge.Windows.AppTests;

public sealed class CompatLayerStatusTests
{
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
    [InlineData(26100, 1742, false)] // early 24H2 before KB5067036 lacks TransferTargets.dll
    [InlineData(26100, 7014, false)]
    [InlineData(26100, 7015, true)]
    [InlineData(26100, 9999, true)]
    [InlineData(26200, 0, true)]
    public void OsProvidesRealApiRespectsBuildAndUbr(int build, int ubr, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.OsProvidesRealApi(build, ubr));

    [Theory]
    [InlineData(26200, 9974, Architecture.X64, true, true)]
    [InlineData(26100, 7015, Architecture.X64, true, true)]
    [InlineData(26100, 7015, Architecture.X64, false, false)] // missing native DLL
    [InlineData(26100, 1742, Architecture.X64, false, false)] // early 24H2
    [InlineData(26100, 7015, Architecture.Arm64, true, false)] // pure ARM64 DLL unusable by x64 WeChat
    [InlineData(26200, 9974, Architecture.Arm64, true, false)]
    [InlineData(22631, 6199, Architecture.X64, false, false)]
    public void OsProvidesUsableApiChecksArchUbrAndNativeDll(
        int build, int ubr, Architecture arch, bool nativeDllExists, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.OsProvidesUsableApi(build, ubr, arch, nativeDllExists));

    [Fact]
    public void EvaluateMatrixCoversAllRealWorldScenarios()
    {
        // 1. x64 Win11 25H2 native ready
        var native = CompatLayerStatus.Evaluate(26200, 9974, Architecture.X64, true, 0, null);
        Assert.Equal(CompatLayerState.NativeReady, native.State);
        Assert.False(native.NeedsAttention);
        Assert.False(native.CanInstallCompatLayer);

        // 2. x64 Win11 24H2 >= 26100.7015 with leftover compat layer
        var leftover = CompatLayerStatus.Evaluate(26100, 7015, Architecture.X64, true, 0, CompatLayerStatus.InstallDir);
        Assert.Equal(CompatLayerState.CompatLeftover, leftover.State);
        Assert.False(leftover.NeedsAttention);

        // 3. x64 Win11 24H2 early build (<26100.7015, no TransferTargets.dll) without compat
        var early24h2 = CompatLayerStatus.Evaluate(26100, 1742, Architecture.X64, false, unchecked((int)0x80040154), null);
        Assert.Equal(CompatLayerState.NeedsCompatX64, early24h2.State);
        Assert.True(early24h2.NeedsAttention);
        Assert.True(early24h2.CanInstallCompatLayer);

        // 4. x64 Win11 24H2 early build WITH working compat -> CompatActive (NOT leftover!)
        var early24h2Compat = CompatLayerStatus.Evaluate(26100, 1742, Architecture.X64, false, 0, CompatLayerStatus.InstallDir);
        Assert.Equal(CompatLayerState.CompatActive, early24h2Compat.State);
        Assert.False(early24h2Compat.NeedsAttention);

        // 5. x64 Win10 22H2 (19045) with compat installed but activation broken (e.g. missing CRT 0x8007007E)
        var broken = CompatLayerStatus.Evaluate(19045, 5000, Architecture.X64, false, unchecked((int)0x8007007E), CompatLayerStatus.InstallDir);
        Assert.Equal(CompatLayerState.CompatBroken, broken.State);
        Assert.True(broken.NeedsAttention);
        Assert.True(broken.CanInstallCompatLayer);
        Assert.Equal("0x8007007E", broken.FormattedHResult);

        // 6. ARM64 Win11 24H2+ without compat (0x800700C1 ERROR_BAD_EXE_FORMAT) -> slim compat supported
        var arm64Needs = CompatLayerStatus.Evaluate(26100, 7015, Architecture.Arm64, true, unchecked((int)0x800700C1), null);
        Assert.Equal(CompatLayerState.NeedsCompatArm64, arm64Needs.State);
        Assert.True(arm64Needs.NeedsAttention);
        Assert.True(arm64Needs.CanInstallCompatLayer);

        // 7. ARM64 Win11 24H2+ with slim compat active
        var arm64Active = CompatLayerStatus.Evaluate(26100, 7015, Architecture.Arm64, true, 0, CompatLayerStatus.InstallDir);
        Assert.Equal(CompatLayerState.CompatActive, arm64Active.State);
        Assert.False(arm64Active.NeedsAttention);

        // 8. ARM64 < 26100 -> explicitly unsupported (must NOT invite compat-layer install!)
        var arm64Pre = CompatLayerStatus.Evaluate(22631, 6199, Architecture.Arm64, false, unchecked((int)0x80040154), null);
        Assert.Equal(CompatLayerState.UnsupportedArm64Pre26100, arm64Pre.State);
        Assert.True(arm64Pre.NeedsAttention);
        Assert.False(arm64Pre.CanInstallCompatLayer);
    }

    [Theory]
    [InlineData("\"C:\\Program Files\\TransferTargetShim\\WeiLaunch.exe\"", true)]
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
