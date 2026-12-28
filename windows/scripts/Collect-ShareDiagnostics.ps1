[CmdletBinding()]
param(
    [string]$OutputDirectory = $PSScriptRoot,
    [string]$InstallRoot = ''
)
$ErrorActionPreference = 'Stop'
$report = New-Object System.Collections.Generic.List[string]
function Record([string]$text) {
    if ($null -eq $text) { $text = '' }
    $report.Add($text.Replace($env:USERPROFILE, '%USERPROFILE%'))
}
function Section([string]$title, [scriptblock]$action) {
    Record "`r`n=== $title ==="
    try { & $action } catch { Record "CHECK ERROR: $($_.Exception.Message)" }
}
Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class ShareDiagnosticToken {
    [DllImport("kernel32.dll", SetLastError=true)] static extern IntPtr OpenProcess(uint access, bool inherit, int pid);
    [DllImport("advapi32.dll", SetLastError=true)] static extern bool OpenProcessToken(IntPtr process, uint access, out IntPtr token);
    [DllImport("advapi32.dll", SetLastError=true)] static extern bool GetTokenInformation(IntPtr token, int infoClass, out int value, int size, out int length);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr handle);
    [DllImport("combase.dll")] static extern int WindowsCreateString([MarshalAs(UnmanagedType.LPWStr)] string sourceString, int length, out IntPtr hstring);
    [DllImport("combase.dll")] static extern int WindowsDeleteString(IntPtr hstring);
    [DllImport("combase.dll")] static extern int RoGetActivationFactory(IntPtr activatableClassId, ref Guid iid, out IntPtr factory);

    public static string Elevated(int pid) {
        IntPtr process = OpenProcess(0x1000, false, pid), token = IntPtr.Zero;
        if (process == IntPtr.Zero) return "Unknown";
        try {
            if (!OpenProcessToken(process, 8, out token)) return "Unknown";
            int value, length;
            return GetTokenInformation(token, 20, out value, 4, out length) ? (value != 0 ? "Yes" : "No") : "Unknown";
        } finally { if (token != IntPtr.Zero) CloseHandle(token); CloseHandle(process); }
    }

    public static int ProbeTransferTargetWatcher() {
        const string cls = "Windows.ApplicationModel.DataTransfer.TransferTargetWatcher";
        IntPtr hstr = IntPtr.Zero, factory = IntPtr.Zero;
        try {
            int hrStr = WindowsCreateString(cls, cls.Length, out hstr);
            if (hrStr != 0 || hstr == IntPtr.Zero) return hrStr != 0 ? hrStr : unchecked((int)0x80004005);
            Guid iid = new Guid("00000035-0000-0000-C000-000000000046");
            return RoGetActivationFactory(hstr, ref iid, out factory);
        } finally {
            if (factory != IntPtr.Zero) Marshal.Release(factory);
            if (hstr != IntPtr.Zero) WindowsDeleteString(hstr);
        }
    }
}
'@

function Resolve-AppRoot([string]$explicit) {
    if ($explicit -and (Test-Path -LiteralPath $explicit)) { return [IO.Path]::GetFullPath($explicit) }
    try {
        $pm = [Windows.Management.Deployment.PackageManager, Windows.Management.Deployment, ContentType=WindowsRuntime]::new()
        $pkg = $pm.FindPackagesForUser('') | Where-Object { $_.Id.Name -eq 'WeChatBridge.Windows.ShareTarget' } | Select-Object -First 1
        if ($pkg -and $pkg.EffectiveExternalPath -and (Test-Path -LiteralPath $pkg.EffectiveExternalPath)) {
            return $pkg.EffectiveExternalPath
        }
    } catch { }
    foreach ($valName in @('InstallDir', 'InstallLocation', 'InstallFolder', 'AppDir')) {
        try {
            $p = (Get-ItemProperty 'HKCU:\Software\WeChatBridge' -Name $valName -ErrorAction SilentlyContinue).$valName
            if ($p -and (Test-Path -LiteralPath $p)) { return $p }
        } catch { }
    }
    return (Join-Path $env:LOCALAPPDATA 'WeChatBridge\App')
}

$appRoot = Resolve-AppRoot $InstallRoot

Section 'System' {
    $os = Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion'
    $cpuArch = (Get-CimInstance Win32_Processor -ErrorAction SilentlyContinue | Select-Object -First 1).Architecture
    $archName = switch ($cpuArch) { 9 { 'x64 (9)' } 12 { 'ARM64 (12)' } 0 { 'x86 (0)' } default { "Other ($cpuArch)" } }
    Record "Collected=$(Get-Date -Format o)"
    Record "Windows=$($os.ProductName) DisplayVersion=$($os.DisplayVersion) Build=$($os.CurrentBuild).$($os.UBR)"
    Record "CpuArchitecture=$archName EnvArch=$env:PROCESSOR_ARCHITECTURE Wow64=$env:PROCESSOR_ARCHITEW6432"
    Record "PowerShell=$($PSVersionTable.PSVersion) CollectorElevated=$([ShareDiagnosticToken]::Elevated($PID))"
    Record "ResolvedAppRoot=$appRoot"
}

Section 'TransferTargetWatcher API & Compat Layer' {
    $nativeDll = Join-Path $env:WINDIR 'System32\TransferTargets.dll'
    if (Test-Path -LiteralPath $nativeDll) {
        $fi = Get-Item -LiteralPath $nativeDll
        Record "NativeTransferTargetsDll=Present Version=$($fi.VersionInfo.FileVersion) Bytes=$($fi.Length)"
    } else {
        Record 'NativeTransferTargetsDll=Missing'
    }
    $hr = [ShareDiagnosticToken]::ProbeTransferTargetWatcher()
    Record ("RoGetActivationFactory(TransferTargetWatcher)=0x{0:X8} (Success={1})" -f ([uint32]$hr), ($hr -eq 0))

    $compatDir = 'C:\Program Files\TransferTargetShim'
    Record "CompatInstallDirPresent=$(Test-Path -LiteralPath $compatDir)"
    $stateJson = Join-Path $compatDir 'install-state.json'
    if (Test-Path -LiteralPath $stateJson) {
        Record "CompatInstallState=$(Get-Content -LiteralPath $stateJson -Raw)"
    }
    foreach ($c in 'TransferTarget','TransferTargetWatcher','TransferTargetDiscoveryOptions') {
        $k = "HKLM:\SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId\Windows.ApplicationModel.DataTransfer.$c"
        if (Test-Path $k) {
            $p = Get-ItemProperty $k
            Record "Class $c DllPath=$($p.DllPath) ActivationType=$($p.ActivationType) Threading=$($p.Threading)"
        } else {
            Record "Class $c Missing"
        }
    }
    foreach ($img in 'Weixin.exe','shareSender.exe') {
        $k = "HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options\$img"
        $dbg = (Get-ItemProperty $k -Name Debugger -ErrorAction SilentlyContinue).Debugger
        Record "IFEO $img Debugger=$(if ($dbg) { $dbg } else { '<none>' })"
    }
    $winmd = @(Get-ChildItem "$env:WINDIR\System32\WinMetadata" -Filter 'Windows.ApplicationModel.DataTransfer*.winmd' -ErrorAction SilentlyContinue)
    Record "WinMetadataFiles=$($winmd.Name -join ', ')"
    $task = Get-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -ErrorAction SilentlyContinue
    Record "CompatGuardTask=$(if ($task) { $task.State } else { '<none>' })"
    foreach ($logFile in @('C:\TTShim\shim.log', 'C:\TTShim\weilaunch.log')) {
        if (Test-Path -LiteralPath $logFile) {
            Record "--- Tail of $logFile ---"
            Get-Content -LiteralPath $logFile -Tail 40 -ErrorAction SilentlyContinue | ForEach-Object { Record $_ }
        }
    }
}

Section 'Installed files' {
    foreach ($relative in @('WeChatBridge.Windows.exe','WeChatBridge.Windows.dll','WeChatBridge.Windows.Core.dll',
        'WeChatBridge.ShareTarget.exe','WeChatBridge.ShareTarget.dll',
        'share-target\WeChatBridge.ShareTarget.exe','share-target\WeChatBridge.ShareTarget.dll',
        'WeChatBridge.ShareTarget.msix','resources.pri','Assets\Square44x44Logo.png','Assets\Square150x150Logo.png')) {
        $path = Join-Path $appRoot $relative
        if (Test-Path -LiteralPath $path -PathType Leaf) {
            $file=Get-Item -LiteralPath $path
            Record "$relative Present=True Bytes=$($file.Length) Version=$($file.VersionInfo.FileVersion)"
        } else { Record "$relative Present=False" }
    }
}

Section 'Share component runtime identity (1.0.5 or later)' {
    $helper=Join-Path $appRoot 'WeChatBridge.ShareTarget.exe'
    if (-not (Test-Path -LiteralPath $helper)) { $helper=Join-Path $appRoot 'share-target\WeChatBridge.ShareTarget.exe' }
    if (-not (Test-Path -LiteralPath $helper)) { Record 'HelperMissing'; return }
    $version=(Get-Item -LiteralPath $helper).VersionInfo.FileVersion
    if ($version -and ([version]$version -lt [version]'1.0.5.0')) { Record 'Older build has no side-effect-free identity probe.'; return }
    $start=New-Object Diagnostics.ProcessStartInfo
    $start.FileName=$helper
    $start.Arguments='--registration-check'
    $start.UseShellExecute=$false
    $start.CreateNoWindow=$true
    $start.RedirectStandardOutput=$true
    $start.RedirectStandardError=$true
    $process=[Diagnostics.Process]::Start($start)
    try {
        $stdout=$process.StandardOutput.ReadToEndAsync()
        $stderr=$process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(15000)) { $process.Kill(); throw 'Identity probe timed out.' }
        Record "Exit=$($process.ExitCode) Output=$($stdout.GetAwaiter().GetResult()) Error=$($stderr.GetAwaiter().GetResult())"
    } finally { $process.Dispose() }
}

Section 'Running WeChat and WeChatBridge processes' {
    $processes = @(Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.ProcessName -match '^(WeChat|Weixin|WeChatApp|shareSender|WeChatBridge\.Windows|WeChatBridge\.ShareTarget)$' })
    if (-not $processes.Count) { Record 'No matching processes. Start WeChat before collecting.' }
    foreach ($process in $processes) {
        $path = ''; $version = ''; $errorText = ''; $started = ''
        try {
            $path=$process.Path
            if ($path) { $version=(Get-Item -LiteralPath $path).VersionInfo.FileVersion }
            $started=$process.StartTime.ToString('o')
        } catch { $errorText=$_.Exception.Message }
        Record "$($process.ProcessName) PID=$($process.Id) Elevated=$([ShareDiagnosticToken]::Elevated($process.Id)) Started=$started Version=$version Path=$path Error=$errorText"
    }
}

Section 'Weixin WinWeixinShare plugin' {
    $pluginRoot = Join-Path $env:APPDATA 'Tencent\xwechat\xplugin\Plugins\WinWeixinShare'
    if (Test-Path -LiteralPath $pluginRoot) {
        Get-ChildItem -LiteralPath $pluginRoot -Recurse -Filter 'shareSender.exe' -ErrorAction SilentlyContinue | ForEach-Object {
            Record "shareSender=$($_.FullName) Bytes=$($_.Length) LastWrite=$($_.LastWriteTime.ToString('o'))"
        }
    } else {
        Record 'WinWeixinShare plugin directory not found.'
    }
}

Section 'Current user ShareTarget registration & peers' {
    $packages=@(Get-AppxPackage | Where-Object { $_.Name -match '^(WeChatBridge\.Windows\.ShareTarget|WorkBuddyShareTarget|WeixinShare)$' })
    Record "MatchedPackageCount=$($packages.Count)"
    foreach($package in $packages) {
        Record "Package=$($package.PackageFullName) Status=$($package.Status) Location=$($package.InstallLocation)"
        if ($package.Name -eq 'WeChatBridge.Windows.ShareTarget') {
            $manifest = Get-AppxPackageManifest -Package $package.PackageFullName
            Record $manifest.OuterXml
        }
    }
}

Section 'Public certificate trust' {
    foreach($check in @(
        @{ File='WeChatBridge.Windows.Dev.cer'; Store='Cert:\LocalMachine\TrustedPeople' },
        @{ File='WeChatBridge.Windows.Dev.cer'; Store='Cert:\CurrentUser\TrustedPeople' },
        # Legacy residue probe only — current installers never write the Root store.
        @{ File='WeChatBridge.Windows.Dev.Root.cer'; Store='Cert:\LocalMachine\Root' }
    )) {
        $path=Join-Path $appRoot ('certs\'+$check.File)
        if (-not (Test-Path -LiteralPath $path)) { Record "$($check.File) ($($check.Store)) Missing"; continue }
        $cert=New-Object Security.Cryptography.X509Certificates.X509Certificate2($path)
        try { Record "$($check.File) Store=$($check.Store) Thumbprint=$($cert.Thumbprint) Trusted=$(Test-Path -LiteralPath ($check.Store+'\'+$cert.Thumbprint))" }
        finally { $cert.Dispose() }
    }
}

Section 'Recent registration diagnostics' {
    $directory=Join-Path $env:LOCALAPPDATA 'WeChatBridge\Logs\Install'
    $files=@(Get-ChildItem -LiteralPath $directory -Filter 'register-sharetarget-*.log' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 4)
    foreach($file in $files) { Record "Log=$($file.Name)"; Get-Content -LiteralPath $file.FullName -Tail 50 | ForEach-Object { Record $_ } }
}

Section 'Recent Appx deployment events for this application' {
    Get-WinEvent -LogName 'Microsoft-Windows-AppXDeploymentServer/Operational' -MaxEvents 150 -ErrorAction Stop |
        Where-Object { $_.Message -match 'WeChatBridge.Windows.ShareTarget' } | Select-Object -First 15 |
        ForEach-Object { Record "Time=$($_.TimeCreated) ID=$($_.Id) Level=$($_.LevelDisplayName) $($_.Message)" }
}

New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$stamp=Get-Date -Format 'yyyyMMdd-HHmmss'
$directory=Join-Path $OutputDirectory "WeChatBridge-Diagnostics-$stamp"
New-Item -ItemType Directory -Path $directory | Out-Null
$report | Set-Content -LiteralPath (Join-Path $directory 'diagnostics.txt') -Encoding UTF8
$zip=Join-Path $OutputDirectory "WeChatBridge-Diagnostics-$stamp.zip"
Compress-Archive -LiteralPath (Join-Path $directory 'diagnostics.txt') -DestinationPath $zip
Write-Host "Diagnostics saved: $zip"
Write-Output $zip
