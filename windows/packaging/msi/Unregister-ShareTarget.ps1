[CmdletBinding()]
param([string]$InstallRoot)
$ErrorActionPreference = 'Stop'
if (-not $InstallRoot) {
    $InstallRoot = $PSScriptRoot
}
$InstallRoot = [IO.Path]::GetFullPath($InstallRoot.Trim().Trim('"'))
$rootWithoutSlash = $InstallRoot.TrimEnd('\', '/')
if ($rootWithoutSlash -match '^[A-Za-z]:$') {
    $InstallRoot = $rootWithoutSlash + '\'
} else {
    $InstallRoot = $rootWithoutSlash
}

$logDirectory = Join-Path $env:LOCALAPPDATA 'WeChatBridge\Logs\Install'
New-Item -ItemType Directory -Path $logDirectory -Force | Out-Null
$log = Join-Path $logDirectory ("unregister-sharetarget-{0}-{1}.log" -f (Get-Date -Format 'yyyyMMdd-HHmmss'), $PID)

function Log([string]$m) {
    Add-Content -Path $log -Value ("{0:O} {1}" -f [DateTimeOffset]::UtcNow, $m)
}

try {
    Log "user=$([Security.Principal.WindowsIdentity]::GetCurrent().User.Value) installRoot=$InstallRoot scriptRoot=$PSScriptRoot"
    Get-Process -Name 'WeChatBridge.ShareTarget', 'WeChatBridge.Windows' -ErrorAction SilentlyContinue |
        Stop-Process -Force -ErrorAction SilentlyContinue
    $packages = Get-AppxPackage -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -in 'WeChatBridge.Windows.ShareTarget', 'ChatBridge.Windows.ShareTarget' }
    foreach ($package in $packages) { Log "removing $($package.PackageFullName)" }
    $packages | Remove-AppxPackage -ErrorAction SilentlyContinue

    # The app self-registers an HKCU Run entry the MSI does not own — clear it so a
    # full uninstall leaves nothing pointing at files that are about to be deleted.
    # Only remove the value while it still commands a binary inside this install
    # folder: anything pointing elsewhere belongs to a different install.
    $runKey = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
    $runValue = 'WeChatBridge.Windows'
    $command = (Get-ItemProperty -Path $runKey -Name $runValue -ErrorAction SilentlyContinue).$runValue
    if ($command -is [string] -and $command.Length -gt 0) {
        $exe = $command.Trim()
        $exe = if ($exe.StartsWith('"')) { ($exe.Substring(1) -split '"')[0] } else { ($exe -split ' ')[0] }
        $normalizedExe = try { [IO.Path]::GetFullPath($exe) } catch { $exe }
        $rootPrefix = $InstallRoot.TrimEnd('\', '/') + '\'
        if ($normalizedExe.StartsWith($rootPrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
            Remove-ItemProperty -Path $runKey -Name $runValue -ErrorAction SilentlyContinue
            Log "removed HKCU Run value $runValue ($normalizedExe)"
        } else {
            Log "kept HKCU Run value $runValue — points outside install root ($normalizedExe)"
        }
    }
    Log "done"
}
catch {
    Log "FAILED $($_.Exception.ToString()) $($_.ErrorDetails.Message)"
    throw
}
