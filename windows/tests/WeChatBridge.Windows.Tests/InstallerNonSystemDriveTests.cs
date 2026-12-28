using System.Diagnostics;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text.Json;
using System.Xml.Linq;

namespace WeChatBridge.Windows.Tests;

/// <summary>
/// Regression tests for B-03 (non-C drive installation support):
/// verifies WiX Bundle/Package/Theme XML contracts for customizable InstallFolder
/// propagation, standalone MSI certificate fallback, registry persistence,
/// trailing-backslash quote safety, and Register/Unregister PowerShell script logic.
/// </summary>
public sealed class InstallerNonSystemDriveTests
{
    private static readonly XNamespace WixNs = "http://wixtoolset.org/schemas/v4/wxs";
    private static readonly XNamespace BalNs = "http://wixtoolset.org/schemas/v4/wxs/bal";
    private static readonly XNamespace ThmNs = "http://wixtoolset.org/schemas/v4/thmutil";

    [Fact]
    public void BundleExposesPersistedOverridableInstallFolderAndPassesToMsi()
    {
        var doc = XDocument.Load(Path.Combine(MsiRoot(), "Bundle.wxs"));
        var bundle = doc.Root!.Element(WixNs + "Bundle")!;

        var installFolderVar = bundle.Elements(WixNs + "Variable")
            .SingleOrDefault(v => v.Attribute("Name")?.Value == "InstallFolder");
        Assert.NotNull(installFolderVar);
        // WiX v4+ requires Type="formatted" so [LocalAppDataFolder] actually expands.
        Assert.Equal("formatted", installFolderVar!.Attribute("Type")?.Value);
        Assert.Equal("yes", installFolderVar.Attribute("Persisted")?.Value);
        Assert.Equal("yes", installFolderVar.Attribute(BalNs + "Overridable")?.Value);
        Assert.Equal(@"[LocalAppDataFolder]WeChatBridge\App", installFolderVar.Attribute("Value")?.Value);

        var ba = bundle.Element(WixNs + "BootstrapperApplication")!
            .Element(BalNs + "WixStandardBootstrapperApplication")!;
        Assert.NotEqual("yes", ba.Attribute("SuppressOptionsUI")?.Value);
        Assert.Equal(@"[InstallFolder]\WeChatBridge.Windows.exe", ba.Attribute("LaunchTarget")?.Value);

        var mainMsi = bundle.Element(WixNs + "Chain")!
            .Elements(WixNs + "MsiPackage")
            .Single(p => p.Attribute("Id")?.Value == "WeChatBridgeMsi");
        var props = mainMsi.Elements(WixNs + "MsiProperty")
            .ToDictionary(p => p.Attribute("Name")!.Value, p => p.Attribute("Value")!.Value);
        Assert.Equal("[InstallFolder]", props["INSTALLFOLDER"]);
        Assert.Equal("1", props["CERTIFICATETRUSTPREPARED"]);
    }

    [Fact]
    public void InstallerThemeExposesOptionsButtonAndInstallFolderPicker()
    {
        var doc = XDocument.Load(Path.Combine(MsiRoot(), "InstallerTheme.xml"));
        var pages = doc.Root!.Element(ThmNs + "Window")!.Elements(ThmNs + "Page")
            .ToDictionary(p => p.Attribute("Name")!.Value, p => p);

        var installPage = pages["Install"];
        var optionsButton = installPage.Elements(ThmNs + "Button")
            .SingleOrDefault(b => b.Attribute("Name")?.Value == "OptionsButton");
        Assert.NotNull(optionsButton);
        Assert.Equal("Options", optionsButton!.Element(ThmNs + "ChangePageAction")?.Attribute("Page")?.Value);

        var optionsPage = pages["Options"];
        Assert.Contains(optionsPage.Elements(ThmNs + "Editbox"),
            e => e.Attribute("Name")?.Value == "InstallFolder");
        Assert.Contains(optionsPage.Descendants(ThmNs + "BrowseDirectoryAction"),
            a => a.Attribute("VariableName")?.Value == "InstallFolder");
    }

    [Fact]
    public void PackagePersistsInstallDirAndSupportsStandaloneAndBurnRegistration()
    {
        var doc = XDocument.Load(Path.Combine(MsiRoot(), "Package.wxs"));
        var pkg = doc.Root!.Element(WixNs + "Package")!;

        var properties = pkg.Elements(WixNs + "Property")
            .ToDictionary(p => p.Attribute("Id")!.Value, p => p);
        Assert.Equal("yes", properties["INSTALLFOLDER"].Attribute("Secure")?.Value);
        Assert.Equal("yes", properties["CERTIFICATETRUSTPREPARED"].Attribute("Secure")?.Value);

        var savedProp = properties["SAVED_INSTALLFOLDER"];
        var search = savedProp.Element(WixNs + "RegistrySearch");
        Assert.NotNull(search);
        Assert.Equal("HKCU", search!.Attribute("Root")?.Value);
        Assert.Equal(@"Software\WeChatBridge", search.Attribute("Key")?.Value);
        Assert.Equal("InstallDir", search.Attribute("Name")?.Value);

        // Remember-Property restore must not overwrite an explicit INSTALLFOLDER override.
        var restore = pkg.Elements(WixNs + "SetProperty")
            .Single(s => s.Attribute("Id")?.Value == "INSTALLFOLDER");
        Assert.Equal("[SAVED_INSTALLFOLDER]", restore.Attribute("Value")?.Value);
        Assert.Contains("NOT INSTALLFOLDER", restore.Attribute("Condition")?.Value ?? string.Empty);

        // ARPINSTALLLOCATION records the chosen non-C folder in Windows Uninstall metadata.
        var arp = pkg.Elements(WixNs + "SetProperty")
            .Single(s => s.Attribute("Id")?.Value == "ARPINSTALLLOCATION");
        Assert.Equal("[INSTALLFOLDER]", arp.Attribute("Value")?.Value);

        // Both prepared (Burn) and standalone (direct MSI) CustomActions must pass
        // -InstallRoot "[INSTALLFOLDER]." so trailing backslash never escapes the quote.
        var setPrepared = pkg.Elements(WixNs + "CustomAction")
            .Single(ca => ca.Attribute("Id")?.Value == "SetRegisterShareTargetPrepared");
        var setStandalone = pkg.Elements(WixNs + "CustomAction")
            .Single(ca => ca.Attribute("Id")?.Value == "SetRegisterShareTargetStandalone");

        Assert.Contains("-InstallRoot \"[INSTALLFOLDER].\"", setPrepared.Attribute("Value")!.Value);
        Assert.Contains("-CertificateTrustPrepared", setPrepared.Attribute("Value")!.Value);
        Assert.Contains("-InstallRoot \"[INSTALLFOLDER].\"", setStandalone.Attribute("Value")!.Value);
        Assert.DoesNotContain("-CertificateTrustPrepared", setStandalone.Attribute("Value")!.Value);

        var unregisterSet = pkg.Elements(WixNs + "SetProperty")
            .Single(s => s.Attribute("Id")?.Value == "UnregisterShareTarget");
        Assert.Contains("-InstallRoot \"[INSTALLFOLDER].\"", unregisterSet.Attribute("Value")!.Value);

        // InstallDir registry value is written under HKCU\Software\WeChatBridge.
        var regValues = doc.Descendants(WixNs + "RegistryValue").ToList();
        Assert.Contains(regValues, r =>
            r.Attribute("Root")?.Value == "HKCU" &&
            r.Attribute("Key")?.Value == @"Software\WeChatBridge" &&
            r.Attribute("Name")?.Value == "InstallDir" &&
            r.Attribute("Value")?.Value == "[INSTALLFOLDER]");

        // Sequence guards: upgrade does not tear down share target; both register CAs are conditioned.
        var sequence = doc.Descendants(WixNs + "InstallExecuteSequence").Single();
        var customSteps = sequence.Elements(WixNs + "Custom")
            .ToDictionary(c => c.Attribute("Action")!.Value, c => c.Attribute("Condition")?.Value ?? string.Empty);
        Assert.Contains("NOT UPGRADINGPRODUCTCODE", customSteps["UnregisterShareTarget"]);
        Assert.Contains("CERTIFICATETRUSTPREPARED", customSteps["SetRegisterShareTargetPrepared"]);
        Assert.Contains("NOT CERTIFICATETRUSTPREPARED", customSteps["SetRegisterShareTargetStandalone"]);
    }

    [Fact]
    public void PackagingAndInstallerScriptsHaveValidPowerShellSyntax()
    {
        if (!OperatingSystem.IsWindows())
            return;

        var scripts = new[]
        {
            Path.Combine(MsiRoot(), "Register-ShareTarget.ps1"),
            Path.Combine(MsiRoot(), "Unregister-ShareTarget.ps1"),
            Path.Combine(MsiRoot(), "build-bundle.ps1"),
            Path.Combine(ScriptsRoot(), "build-installer.ps1"),
            Path.Combine(ScriptsRoot(), "pack-msix.ps1"),
            Path.Combine(ScriptsRoot(), "register-dev.ps1"),
            Path.Combine(ScriptsRoot(), "unregister-dev.ps1"),
        };

        var scriptListLiteral = string.Join(",", scripts.Select(s => $"'{s.Replace("'", "''")}'"));
        var command = $"$errs = @(); foreach ($f in @({scriptListLiteral})) {{ $t=$null; $e=$null; [void][Management.Automation.Language.Parser]::ParseFile($f, [ref]$t, [ref]$e); foreach ($x in $e) {{ $errs += \"$f`: $($x.Message)\" }} }}; if ($errs.Count -gt 0) {{ $errs -join [Environment]::NewLine; exit 1 }}";
        var (exitCode, stdout, stderr) = RunPowerShell(command);
        Assert.True(exitCode == 0, $"PowerShell syntax errors:\n{stdout}\n{stderr}");
    }

    [Fact]
    public void RegisterScriptNormalizesPathsHandlesTrailingBackslashAndRepairsAcl()
    {
        if (!OperatingSystem.IsWindows())
            return;

        var script = Path.Combine(MsiRoot(), "Register-ShareTarget.ps1");
        var scratchBase = Directory.Exists(@"D:\")
            ? Path.Combine(@"D:\", "WeChatB-Hub", "_scratch", "b03-unit-" + Guid.NewGuid().ToString("N"))
            : Path.Combine(Path.GetTempPath(), "b03-unit-" + Guid.NewGuid().ToString("N"));
        // Use a temp dir under user temp if D:\WeChatB-Hub\_scratch is not writable (e.g. CI).
        try
        {
            Directory.CreateDirectory(scratchBase);
        }
        catch
        {
            scratchBase = Path.Combine(Path.GetTempPath(), "b03-unit-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(scratchBase);
        }

        var chineseSpaceDir = Path.Combine(scratchBase, "Program Files", "微信流 App");
        var assetsDir = Path.Combine(chineseSpaceDir, "Assets");
        Directory.CreateDirectory(assetsDir);
        File.WriteAllText(Path.Combine(chineseSpaceDir, "resources.pri"), "dummy");

        try
        {
            // Strip inherited ACLs so S-1-15-2-1 (ALL APPLICATION PACKAGES) is missing,
            // simulating a private user-created directory on a non-C drive.
            var restricted = new DirectoryInfo(chineseSpaceDir).GetAccessControl();
            restricted.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
            var currentUser = WindowsIdentity.GetCurrent().User!;
            restricted.AddAccessRule(new FileSystemAccessRule(
                currentUser,
                FileSystemRights.FullControl,
                InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit,
                PropagationFlags.None,
                AccessControlType.Allow));
            new DirectoryInfo(chineseSpaceDir).SetAccessControl(restricted);

            // Pass path using WiX's "[INSTALLFOLDER]." convention (trailing backslash + dot).
            var (exitCode, stdout, stderr) = RunPowerShellFile(
                script,
                $"-InstallRoot \"{chineseSpaceDir}\\.\" -ValidateLocationOnly");

            Assert.True(exitCode == 0, $"ValidateLocationOnly failed ({exitCode}): {stdout} {stderr}");
            using var doc = JsonDocument.Parse(stdout.Trim());
            var root = doc.RootElement;
            Assert.Equal(chineseSpaceDir, root.GetProperty("InstallRoot").GetString());
            Assert.Equal(chineseSpaceDir, root.GetProperty("QuotedInstallRootArg").GetString());
            Assert.Equal("NTFS", root.GetProperty("DriveFormat").GetString());
            Assert.False(root.GetProperty("IsDriveRoot").GetBoolean());
            Assert.True(root.GetProperty("PermissionsEnsured").GetBoolean());

            // Verify ALL APPLICATION PACKAGES (S-1-15-2-1) now has inherited ReadAndExecute.
            var afterAcl = new DirectoryInfo(chineseSpaceDir).GetAccessControl();
            var allAppPackages = new SecurityIdentifier("S-1-15-2-1");
            var hasAllAppPackagesRx = false;
            foreach (FileSystemAccessRule rule in afterAcl.GetAccessRules(true, true, typeof(SecurityIdentifier)))
            {
                if (rule.IdentityReference == allAppPackages &&
                    rule.AccessControlType == AccessControlType.Allow &&
                    (rule.FileSystemRights & FileSystemRights.ReadAndExecute) == FileSystemRights.ReadAndExecute)
                {
                    hasAllAppPackagesRx = true;
                    break;
                }
            }
            Assert.True(hasAllAppPackagesRx, "Expected S-1-15-2-1 (ALL APPLICATION PACKAGES) ReadAndExecute ACE after repair.");

            // Bare drive root must normalize cleanly and append '.' for quote-safe CLI args without mutating root ACL.
            var driveRoot = Path.GetPathRoot(chineseSpaceDir)!;
            var (rootExit, rootOut, rootErr) = RunPowerShellFile(
                script,
                $"-InstallRoot \"{driveRoot}.\" -ValidateLocationOnly");
            Assert.True(rootExit == 0, $"Drive root validation failed: {rootOut} {rootErr}");
            using var rootDoc = JsonDocument.Parse(rootOut.Trim());
            Assert.Equal(driveRoot, rootDoc.RootElement.GetProperty("InstallRoot").GetString());
            Assert.Equal(driveRoot + ".", rootDoc.RootElement.GetProperty("QuotedInstallRootArg").GetString());
            Assert.True(rootDoc.RootElement.GetProperty("IsDriveRoot").GetBoolean());
            Assert.False(rootDoc.RootElement.GetProperty("AclModified").GetBoolean());
        }
        finally
        {
            try
            {
                if (Directory.Exists(scratchBase))
                    Directory.Delete(scratchBase, recursive: true);
            }
            catch
            {
                // Best-effort scratch cleanup.
            }
        }
    }

    [Fact]
    public void RegisterScriptRejectsUncNetworkPathWithActionableError()
    {
        if (!OperatingSystem.IsWindows())
            return;

        var script = Path.Combine(MsiRoot(), "Register-ShareTarget.ps1");
        var (exitCode, stdout, stderr) = RunPowerShellFile(
            script,
            "-InstallRoot \"\\\\server\\share\\WeChatBridge\" -ValidateLocationOnly");

        Assert.NotEqual(0, exitCode);
        var combined = stdout + "\n" + stderr;
        Assert.Contains("NTFS", combined, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void UnregisterScriptEnforcesDirectoryBoundaryWhenMatchingRunKey()
    {
        var scriptText = File.ReadAllText(Path.Combine(MsiRoot(), "Unregister-ShareTarget.ps1"));
        Assert.Contains("param([string]$InstallRoot)", scriptText);
        Assert.Contains("$rootPrefix = $InstallRoot.TrimEnd('\\', '/') + '\\'", scriptText);
        Assert.Contains("$normalizedExe.StartsWith($rootPrefix, [System.StringComparison]::OrdinalIgnoreCase)", scriptText);
    }

    private static (int ExitCode, string Stdout, string Stderr) RunPowerShell(string command)
    {
        var psi = new ProcessStartInfo
        {
            FileName = Path.Combine(Environment.SystemDirectory, @"WindowsPowerShell\v1.0\powershell.exe"),
            Arguments = $"-NoProfile -NonInteractive -ExecutionPolicy Bypass -Command \"{command.Replace("\"", "\\\"")}\"",
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        using var process = Process.Start(psi)!;
        var stdout = process.StandardOutput.ReadToEnd();
        var stderr = process.StandardError.ReadToEnd();
        Assert.True(process.WaitForExit(30_000), "PowerShell invocation timed out.");
        return (process.ExitCode, stdout, stderr);
    }

    private static (int ExitCode, string Stdout, string Stderr) RunPowerShellFile(string scriptPath, string extraArgs)
    {
        var psi = new ProcessStartInfo
        {
            FileName = Path.Combine(Environment.SystemDirectory, @"WindowsPowerShell\v1.0\powershell.exe"),
            Arguments = $"-NoProfile -NonInteractive -ExecutionPolicy Bypass -File \"{scriptPath}\" {extraArgs}",
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        using var process = Process.Start(psi)!;
        var stdout = process.StandardOutput.ReadToEnd();
        var stderr = process.StandardError.ReadToEnd();
        Assert.True(process.WaitForExit(30_000), "PowerShell script invocation timed out.");
        return (process.ExitCode, stdout, stderr);
    }

    private static string MsiRoot() => Path.Combine(WindowsRoot(), "packaging", "msi");

    private static string ScriptsRoot() => Path.Combine(WindowsRoot(), "scripts");

    private static string WindowsRoot()
    {
        for (var directory = new DirectoryInfo(AppContext.BaseDirectory); directory is not null; directory = directory.Parent)
        {
            var candidate = Path.Combine(directory.FullName, "windows");
            if (Directory.Exists(Path.Combine(candidate, "packaging", "msi")))
                return candidate;
        }
        throw new DirectoryNotFoundException($"windows root was not found above {AppContext.BaseDirectory}.");
    }
}
