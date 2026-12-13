using System.Diagnostics;
using WeChatBridge.Windows.Core.Updates;

namespace WeChatBridge.Windows.Tests.Updates;

public sealed class UpdateInstallerTests
{
    [Fact]
    public void RejectsMissingNonExeTamperedAndNonPeInstallers()
    {
        var tempDir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var validPe = TestUpdateHelpers.CreateMinimalPeBytes("installer-ok");
            var validSha = TestUpdateHelpers.Sha256Hex(validPe);

            // Missing file
            Assert.False(UpdateInstaller.VerifyInstaller(Path.Combine(tempDir, "missing.exe"), validSha, out _));

            // Non-.exe file
            var zipPath = Path.Combine(tempDir, "WeChatBridge-1.1.18-Windows-Setup.zip");
            File.WriteAllBytes(zipPath, validPe);
            Assert.False(UpdateInstaller.VerifyInstaller(zipPath, validSha, out _));

            // Tampered SHA-256
            var exePath = Path.Combine(tempDir, "WeChatBridge-1.1.18-Windows-Setup.exe");
            File.WriteAllBytes(exePath, validPe);
            Assert.False(UpdateInstaller.VerifyInstaller(exePath, new string('f', 64), out _));
            Assert.Throws<InvalidOperationException>(() => UpdateInstaller.BuildLaunchPlan(exePath, new string('f', 64)));

            // Non-PE .exe even with matching SHA-256
            var badExeBytes = new byte[128];
            var badExePath = Path.Combine(tempDir, "Bad.exe");
            File.WriteAllBytes(badExePath, badExeBytes);
            Assert.False(UpdateInstaller.VerifyInstaller(badExePath, TestUpdateHelpers.Sha256Hex(badExeBytes), out _));

            // Valid PE .exe with uppercase SHA-256
            Assert.True(UpdateInstaller.VerifyInstaller(exePath, validSha.ToUpperInvariant(), out var error));
            Assert.Null(error);
        }
        finally
        {
            Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public void BuildLaunchPlanAndScriptContainWaitPassiveInstallAndRelaunch()
    {
        var tempDir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var peBytes = TestUpdateHelpers.CreateMinimalPeBytes("valid-setup");
            var sha = TestUpdateHelpers.Sha256Hex(peBytes);
            var installerPath = Path.Combine(tempDir, "WeChatBridge-1.1.18-Windows-Setup.exe");
            File.WriteAllBytes(installerPath, peBytes);

            var relaunchPath = @"D:\Apps (Custom)\微信流\WeChatBridge.Windows.exe";
            var now = new DateTimeOffset(2026, 12, 13, 12, 34, 56, 789, TimeSpan.Zero);

            var plan = UpdateInstaller.BuildLaunchPlan(
                installerPath,
                sha,
                currentProcessId: 4242,
                relaunchExecutablePath: relaunchPath,
                scriptDirectory: tempDir,
                nowUtc: now);

            Assert.Equal(installerPath, plan.InstallerPath);
            Assert.Equal("/passive /norestart", plan.InstallerArguments);
            Assert.Equal("cmd.exe", plan.ShellFileName);
            Assert.EndsWith("apply-update-20261213-123456789.cmd", plan.HandoffScriptPath, StringComparison.Ordinal);
            Assert.Contains(plan.HandoffScriptPath, plan.ShellArguments, StringComparison.Ordinal);

            var script = plan.HandoffScriptContent;
            Assert.Contains("chcp 65001 >nul", script, StringComparison.Ordinal);
            Assert.Contains("PID eq 4242", script, StringComparison.Ordinal);
            Assert.Contains("\"%INSTALLER%\" /passive /norestart", script, StringComparison.Ordinal);
            Assert.Contains("if not \"%INSTALL_EXIT%\"==\"0\" goto :cleanup", script, StringComparison.Ordinal);
            Assert.Contains(relaunchPath, script, StringComparison.Ordinal);
            Assert.Contains(@"%LOCALAPPDATA%\WeChatBridge\App\WeChatBridge.Windows.exe", script, StringComparison.Ordinal);
            Assert.Contains("del \"%~f0\"", script, StringComparison.Ordinal);
        }
        finally
        {
            Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public void LaunchAndHandoffWritesScriptAndInvokesStarterAndCleansUpOnStartFailure()
    {
        var tempDir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var peBytes = TestUpdateHelpers.CreateMinimalPeBytes("handoff-test");
            var sha = TestUpdateHelpers.Sha256Hex(peBytes);
            var installerPath = Path.Combine(tempDir, "WeChatBridge-1.1.18-Windows-Setup.exe");
            File.WriteAllBytes(installerPath, peBytes);

            ProcessStartInfo? capturedStartInfo = null;
            var ok = UpdateInstaller.LaunchAndHandoff(
                installerPath,
                sha,
                currentProcessId: 9001,
                relaunchExecutablePath: @"C:\Apps\WeChatBridge.Windows.exe",
                scriptDirectory: tempDir,
                processStarter: psi =>
                {
                    capturedStartInfo = psi;
                    return true;
                });

            Assert.True(ok.Launched);
            Assert.NotNull(ok.Plan);
            Assert.True(File.Exists(ok.Plan!.HandoffScriptPath));
            Assert.NotNull(capturedStartInfo);
            Assert.Equal("cmd.exe", capturedStartInfo!.FileName);
            Assert.True(capturedStartInfo.CreateNoWindow);
            Assert.False(capturedStartInfo.UseShellExecute);

            // Failed starter cleans up script file
            var failed = UpdateInstaller.LaunchAndHandoff(
                installerPath,
                sha,
                currentProcessId: 9001,
                relaunchExecutablePath: @"C:\Apps\WeChatBridge.Windows.exe",
                scriptDirectory: tempDir,
                nowUtc: new DateTimeOffset(2026, 12, 13, 13, 0, 0, TimeSpan.Zero),
                processStarter: _ => false);

            Assert.False(failed.Launched);
            Assert.NotNull(failed.Plan);
            Assert.False(File.Exists(failed.Plan!.HandoffScriptPath));
        }
        finally
        {
            Directory.Delete(tempDir, recursive: true);
        }
    }
}
