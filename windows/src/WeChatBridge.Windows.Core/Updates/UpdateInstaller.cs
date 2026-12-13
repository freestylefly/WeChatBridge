using System.Diagnostics;
using System.Diagnostics.CodeAnalysis;
using System.Globalization;
using System.Text;

namespace WeChatBridge.Windows.Core.Updates;

/// <summary>
/// Pure launch plan produced by <see cref="UpdateInstaller.BuildLaunchPlan"/>
/// for deterministic testing and execution.
/// </summary>
public sealed record UpdateLaunchPlan
{
    public required string InstallerPath { get; init; }
    public required string InstallerArguments { get; init; }
    public required string HandoffScriptPath { get; init; }
    public required string HandoffScriptContent { get; init; }
    public required string ShellFileName { get; init; }
    public required string ShellArguments { get; init; }
    public int? WaitForProcessId { get; init; }
    public string? RelaunchExecutablePath { get; init; }
}

public sealed record UpdateHandoffResult(
    bool Launched,
    UpdateLaunchPlan? Plan,
    string? ErrorMessage);

/// <summary>
/// Verifies a downloaded <c>.exe</c> installer (existence, extension, SHA-256,
/// and PE header) and generates/launches a detached handoff script that waits
/// for the current app process to exit, runs <c>/passive /norestart</c>, and
/// relaunches <c>WeChatBridge.Windows.exe</c> on exit code 0.
/// </summary>
public static class UpdateInstaller
{
    public const string DefaultInstallerArguments = "/passive /norestart";
    private const int MaxWaitSeconds = 30;
    private static readonly char[] UnsafeBatchPathChars = ['"', '\r', '\n', '%', '!'];
    private static readonly UTF8Encoding Utf8NoBom = new(encoderShouldEmitUTF8Identifier: false);

    public static string DefaultRelaunchExecutablePath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "WeChatBridge",
        "App",
        "WeChatBridge.Windows.exe");

    /// <summary>
    /// Verifies that <paramref name="installerPath"/> exists, has a <c>.exe</c>
    /// extension, matches <paramref name="expectedSha256"/>, and has a valid PE
    /// header (<c>MZ</c> + <c>PE\0\0</c>).
    /// </summary>
    public static bool VerifyInstaller(
        string installerPath,
        string expectedSha256,
        [NotNullWhen(false)] out string? error)
    {
        if (string.IsNullOrWhiteSpace(installerPath))
        {
            error = "Installer path must not be empty.";
            return false;
        }

        if (!installerPath.EndsWith(".exe", StringComparison.OrdinalIgnoreCase))
        {
            error = $"Installer must be an .exe file, got '{Path.GetFileName(installerPath)}'.";
            return false;
        }

        if (!IsSafeBatchPath(installerPath))
        {
            error = "Installer path contains characters that are unsafe for batch handoff.";
            return false;
        }

        return UpdateDownloader.VerifyDownloadedFile(
            installerPath,
            expectedSha256,
            requirePeIfExe: true,
            out _,
            out error);
    }

    /// <summary>
    /// Pure function that constructs the Windows <c>.cmd</c> handoff script.
    /// Avoids parenthesized <c>if (...)</c> blocks around paths so directories
    /// like <c>Program Files (x86)</c> never break batch parsing.
    /// </summary>
    public static string GenerateHandoffScript(
        string installerPath,
        int? waitForProcessId,
        string? relaunchExecutablePath,
        string installerArguments = DefaultInstallerArguments)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(installerPath);
        if (!IsSafeBatchPath(installerPath))
            throw new ArgumentException("Installer path contains unsafe characters.", nameof(installerPath));

        if (!string.IsNullOrWhiteSpace(relaunchExecutablePath) && !IsSafeBatchPath(relaunchExecutablePath))
            throw new ArgumentException("Relaunch executable path contains unsafe characters.", nameof(relaunchExecutablePath));

        var effectiveArgs = string.IsNullOrWhiteSpace(installerArguments)
            ? DefaultInstallerArguments
            : installerArguments.Trim();

        var sb = new StringBuilder();
        sb.AppendLine("@echo off");
        sb.AppendLine("chcp 65001 >nul");
        sb.AppendLine("setlocal");
        sb.Append("set \"INSTALLER=").Append(installerPath).AppendLine("\"");
        if (!string.IsNullOrWhiteSpace(relaunchExecutablePath))
            sb.Append("set \"RELAUNCH=").Append(relaunchExecutablePath.Trim()).AppendLine("\"");
        else
            sb.AppendLine("set \"RELAUNCH=\"");

        sb.AppendLine();
        if (waitForProcessId is > 0)
        {
            var pidText = waitForProcessId.Value.ToString(CultureInfo.InvariantCulture);
            sb.AppendLine("set /a WAIT_COUNT=0");
            sb.AppendLine(":wait_loop");
            sb.Append("tasklist /FI \"PID eq ").Append(pidText)
              .Append("\" /FO CSV /NH 2>nul | findstr /C:\",\\\"").Append(pidText).AppendLine("\\\",\" >nul");
            sb.AppendLine("if errorlevel 1 goto :run_installer");
            sb.AppendLine("set /a WAIT_COUNT+=1");
            sb.Append("if %WAIT_COUNT% GEQ ").Append(MaxWaitSeconds.ToString(CultureInfo.InvariantCulture)).AppendLine(" goto :run_installer");
            sb.AppendLine("ping -n 2 127.0.0.1 >nul");
            sb.AppendLine("goto :wait_loop");
        }
        else
        {
            sb.AppendLine("ping -n 3 127.0.0.1 >nul");
        }

        sb.AppendLine();
        sb.AppendLine(":run_installer");
        sb.Append("\"%INSTALLER%\" ").AppendLine(effectiveArgs);
        sb.AppendLine("set \"INSTALL_EXIT=%ERRORLEVEL%\"");
        sb.AppendLine("if not \"%INSTALL_EXIT%\"==\"0\" goto :cleanup");
        sb.AppendLine();
        sb.AppendLine("if \"%RELAUNCH%\"==\"\" goto :fallback_relaunch");
        sb.AppendLine("if not exist \"%RELAUNCH%\" goto :fallback_relaunch");
        sb.AppendLine("start \"\" \"%RELAUNCH%\"");
        sb.AppendLine("goto :cleanup");
        sb.AppendLine();
        sb.AppendLine(":fallback_relaunch");
        sb.AppendLine("if exist \"%LOCALAPPDATA%\\WeChatBridge\\App\\WeChatBridge.Windows.exe\" start \"\" \"%LOCALAPPDATA%\\WeChatBridge\\App\\WeChatBridge.Windows.exe\"");
        sb.AppendLine();
        sb.AppendLine(":cleanup");
        sb.AppendLine("endlocal");
        sb.AppendLine("del \"%~f0\" >nul 2>&1");
        sb.AppendLine("exit /b 0");

        return sb.ToString();
    }

    /// <summary>
    /// Validates the installer file (existence, <c>.exe</c>, SHA-256, PE header)
    /// and builds a complete <see cref="UpdateLaunchPlan"/> without touching
    /// the filesystem or starting a process.
    /// </summary>
    public static UpdateLaunchPlan BuildLaunchPlan(
        string installerPath,
        string expectedSha256,
        int? currentProcessId = null,
        string? relaunchExecutablePath = null,
        string? scriptDirectory = null,
        DateTimeOffset? nowUtc = null)
    {
        if (!VerifyInstaller(installerPath, expectedSha256, out var error))
            throw new InvalidOperationException(error);

        var fullInstallerPath = Path.GetFullPath(installerPath);
        var effectiveDir = string.IsNullOrWhiteSpace(scriptDirectory)
            ? UpdateDownloader.DefaultDownloadDirectory
            : Path.GetFullPath(scriptDirectory);

        var timestamp = (nowUtc ?? DateTimeOffset.UtcNow)
            .ToUniversalTime()
            .ToString("yyyyMMdd-HHmmssfff", CultureInfo.InvariantCulture);

        var scriptPath = Path.Combine(effectiveDir, $"apply-update-{timestamp}.cmd");
        if (!IsSafeBatchPath(scriptPath))
            throw new InvalidOperationException("Handoff script path contains unsafe characters.");

        var effectiveRelaunch = string.IsNullOrWhiteSpace(relaunchExecutablePath)
            ? DefaultRelaunchExecutablePath
            : Path.GetFullPath(relaunchExecutablePath);

        if (!IsSafeBatchPath(effectiveRelaunch))
            throw new InvalidOperationException("Relaunch executable path contains unsafe characters.");

        var scriptContent = GenerateHandoffScript(
            fullInstallerPath,
            currentProcessId,
            effectiveRelaunch,
            DefaultInstallerArguments);

        return new UpdateLaunchPlan
        {
            InstallerPath = fullInstallerPath,
            InstallerArguments = DefaultInstallerArguments,
            HandoffScriptPath = scriptPath,
            HandoffScriptContent = scriptContent,
            ShellFileName = "cmd.exe",
            ShellArguments = $"/d /c \"\"{scriptPath}\"\"",
            WaitForProcessId = currentProcessId,
            RelaunchExecutablePath = effectiveRelaunch,
        };
    }

    /// <summary>
    /// Verifies the installer, writes the handoff script to disk, and launches
    /// it detached via <c>cmd.exe</c>. The caller should exit its own process
    /// after <see cref="UpdateHandoffResult.Launched"/> returns <c>true</c>.
    /// </summary>
    public static UpdateHandoffResult LaunchAndHandoff(
        string installerPath,
        string expectedSha256,
        int? currentProcessId = null,
        string? relaunchExecutablePath = null,
        string? scriptDirectory = null,
        DateTimeOffset? nowUtc = null,
        Func<ProcessStartInfo, bool>? processStarter = null)
    {
        UpdateLaunchPlan plan;
        try
        {
            plan = BuildLaunchPlan(
                installerPath,
                expectedSha256,
                currentProcessId ?? Environment.ProcessId,
                relaunchExecutablePath ?? Environment.ProcessPath,
                scriptDirectory,
                nowUtc);
        }
        catch (Exception ex) when (ex is InvalidOperationException or ArgumentException)
        {
            return new UpdateHandoffResult(false, null, ex.Message);
        }

        try
        {
            var scriptDir = Path.GetDirectoryName(plan.HandoffScriptPath);
            if (!string.IsNullOrEmpty(scriptDir))
                Directory.CreateDirectory(scriptDir);

            File.WriteAllText(plan.HandoffScriptPath, plan.HandoffScriptContent, Utf8NoBom);

            var startInfo = new ProcessStartInfo
            {
                FileName = plan.ShellFileName,
                Arguments = plan.ShellArguments,
                UseShellExecute = false,
                CreateNoWindow = true,
                WorkingDirectory = scriptDir ?? UpdateDownloader.DefaultDownloadDirectory,
            };

            var started = processStarter is not null
                ? processStarter(startInfo)
                : Process.Start(startInfo) is not null;

            if (!started)
            {
                TryDeleteFile(plan.HandoffScriptPath);
                return new UpdateHandoffResult(false, plan, "Failed to start update handoff process.");
            }

            return new UpdateHandoffResult(true, plan, null);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception or InvalidOperationException)
        {
            TryDeleteFile(plan.HandoffScriptPath);
            return new UpdateHandoffResult(false, plan, ex.Message);
        }
    }

    private static bool IsSafeBatchPath(string path) =>
        !string.IsNullOrWhiteSpace(path) && path.IndexOfAny(UnsafeBatchPathChars) < 0;

    private static void TryDeleteFile(string path)
    {
        try
        {
            if (File.Exists(path))
                File.Delete(path);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            // Best-effort cleanup.
        }
    }
}
