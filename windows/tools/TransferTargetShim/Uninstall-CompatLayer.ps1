#Requires -Version 5.1
<#
.SYNOPSIS
  Remove the Weixin share-panel compatibility layer installed by
  Install-CompatLayer.ps1 or Manage-CompatLayer.ps1.
  Order matters: watchdog and IFEO hooks are removed BEFORE files so Weixin
  never dies on a dangling Debugger, and foreign third-party IFEO hooks are
  never touched.
#>
param(
    [string]$InstallDir = 'C:\Program Files\TransferTargetShim',
    [switch]$KeepWorkDir,
    [switch]$Silent,
    [string]$LogPath = ''
)
$ErrorActionPreference = 'Stop'

function Write-CompatLog([string]$Message) {
    if ($LogPath) {
        try {
            $dir = Split-Path -Parent $LogPath
            if ($dir -and -not (Test-Path -LiteralPath $dir)) {
                New-Item -ItemType Directory -Path $dir -Force | Out-Null
            }
            Add-Content -LiteralPath $LogPath -Value ("{0:O} [Uninstall] {1}" -f [DateTimeOffset]::UtcNow, $Message) -Encoding UTF8
        } catch { }
    }
    if (-not $Silent) {
        Write-Host $Message
    }
}

function Format-QuotedArg([string]$Value) {
    if ($null -eq $Value) { return '""' }
    $escaped = $Value.Replace('"', '\"')
    if ($escaped.EndsWith('\')) { $escaped += '.' }
    return "`"$escaped`""
}

$principal = [Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    if ($Silent) {
        throw 'Administrator privileges are required for silent compat-layer uninstallation.'
    }
    $argList = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Format-QuotedArg $PSCommandPath))
    foreach ($kv in $MyInvocation.BoundParameters.GetEnumerator()) {
        if ($kv.Value -is [switch]) {
            if ($kv.Value.IsPresent) { $argList += "-$($kv.Key)" }
        } else {
            $argList += "-$($kv.Key)"
            $argList += (Format-QuotedArg ([string]$kv.Value))
        }
    }
    $p = Start-Process powershell.exe -Verb RunAs -ArgumentList $argList -Wait -PassThru
    exit $p.ExitCode
}

function Ensure-FileOpsType {
    if ('TTShim.FileOps' -as [type]) { return }
    Add-Type -Namespace TTShim -Name FileOps -MemberDefinition @'
[DllImport("kernel32.dll", SetLastError=true, CharSet=CharSet.Unicode)]
public static extern bool MoveFileExW(string lpExistingFileName, string lpNewFileName, uint dwFlags);
'@ -ErrorAction Stop
}

function Schedule-DeleteOnReboot([string]$path) {
    try {
        Ensure-FileOpsType
        [TTShim.FileOps]::MoveFileExW($path, $null, 4) | Out-Null
    } catch { }
}

function Remove-FileLockedSafe([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) { return $false }
    try {
        Remove-Item -LiteralPath $Path -Force -ErrorAction Stop
        return $false
    } catch {
        $oldPath = "$Path.old.$(Get-Date -Format 'yyyyMMddHHmmss')-$PID"
        $target = $Path
        try {
            [IO.File]::Move($Path, $oldPath)
            $target = $oldPath
        } catch { }
        Schedule-DeleteOnReboot $target
        return $true
    }
}

function Remove-DirectoryLockedSafe([string]$DirPath) {
    if (-not (Test-Path -LiteralPath $DirPath)) { return $false }
    $deferred = $false
    Get-ChildItem -LiteralPath $DirPath -Recurse -File -Force -ErrorAction SilentlyContinue | ForEach-Object {
        if (Remove-FileLockedSafe $_.FullName) { $deferred = $true }
    }
    Get-ChildItem -LiteralPath $DirPath -Recurse -Directory -Force -ErrorAction SilentlyContinue |
        Sort-Object { $_.FullName.Length } -Descending | ForEach-Object {
            try { Remove-Item -LiteralPath $_.FullName -Force -ErrorAction Stop }
            catch {
                Schedule-DeleteOnReboot $_.FullName
                $deferred = $true
            }
        }
    try {
        Remove-Item -LiteralPath $DirPath -Recurse -Force -ErrorAction Stop
    } catch {
        Schedule-DeleteOnReboot $DirPath
        $deferred = $true
    }
    return $deferred
}

$InstallDir = [IO.Path]::GetFullPath($InstallDir.Trim().Trim('"')).TrimEnd('\', '/')
$Here = Split-Path -Parent $PSCommandPath
$Shim = Join-Path $Here 'shim.ps1'
if (-not (Test-Path -LiteralPath $Shim)) {
    $altShim = Join-Path $InstallDir 'shim.ps1'
    if (Test-Path -LiteralPath $altShim) { $Shim = $altShim }
}
$Ifeo = 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options'
$Targets = 'Weixin.exe', 'shareSender.exe'

Write-CompatLog "Uninstalling compat layer (installDir=$InstallDir, keepWorkDir=$KeepWorkDir)"

# 0) Watchdog task first — it must not resurrect hooks after we've removed them.
Unregister-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -Confirm:$false -ErrorAction SilentlyContinue

# 1) IFEO first — restore any pre-existing Debugger backed up at install time,
#    otherwise delete ONLY our own WeiLaunch.exe Debugger (never touch foreign hooks).
$stateFile = Join-Path $InstallDir 'install-state.json'
$backup = @{}
if (Test-Path -LiteralPath $stateFile) {
    try { $backup = (Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json).ifeoBackup } catch { }
}
$ours = @(
    (Join-Path $InstallDir 'WeiLaunch.exe'),
    'C:\Program Files\TransferTargetShim\WeiLaunch.exe',
    'C:\TTShim\WeiLaunch.exe'
) | Select-Object -Unique

foreach ($t in $Targets) {
    $k = Join-Path $Ifeo $t
    if (-not (Test-Path $k)) { continue }
    $current = (Get-ItemProperty $k -Name Debugger -ErrorAction SilentlyContinue).Debugger
    if (-not $current) { continue }
    $currentExe = if ($current -match '^"([^"]+)"') { $Matches[1] } elseif ($current -match '^(\S+)') { $Matches[1] } else { '' }
    $isOurs = ($ours -contains $currentExe) -or ([IO.Path]::GetFileName($currentExe) -ieq 'WeiLaunch.exe')
    if (-not $isOurs) {
        Write-CompatLog "IFEO $t : kept non-WeChatBridge Debugger '$current'"
        continue
    }
    $prior = if ($backup) { $backup.$t } else { $null }
    $priorExe = if ($prior -match '^"([^"]+)"') { $Matches[1] } elseif ($prior -match '^(\S+)') { $Matches[1] } else { $null }
    if ($prior -and $priorExe -and (Test-Path ([Environment]::ExpandEnvironmentVariables($priorExe)))) {
        Set-ItemProperty $k -Name Debugger -Value $prior
        Write-CompatLog "IFEO $t : restored pre-existing Debugger"
    } else {
        if ($prior) { Write-CompatLog "WARNING: IFEO $t backed-up Debugger target '$priorExe' is gone — removing instead of restoring" }
        Remove-ItemProperty $k -Name Debugger -ErrorAction SilentlyContinue
        Write-CompatLog "IFEO $t : Debugger removed"
    }
}

Get-Process -Name 'shareSender' -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue

# 2) Classes + files + winmd via the shared script (keeps ACL restore & locked-file safe delete).
if (Test-Path -LiteralPath $Shim) {
    $shimOut = & $Shim -Action uninstall -InstallDir $InstallDir 2>&1
    if ($shimOut) { Write-CompatLog ($shimOut -join '; ') }
} else {
    Write-CompatLog 'WARNING: shim.ps1 not found — removing install dir only'
    Remove-DirectoryLockedSafe $InstallDir | Out-Null
}
Remove-FileLockedSafe $stateFile | Out-Null

# Always remove legacy deployed binaries from C:\TTShim even if -KeepWorkDir is set.
foreach ($legacyBin in @('C:\TTShim\TransferTargetShim.dll', 'C:\TTShim\WeiLaunch.exe')) {
    if (Test-Path -LiteralPath $legacyBin) {
        Remove-FileLockedSafe $legacyBin | Out-Null
    }
}

if (-not $KeepWorkDir) {
    $deferredWork = Remove-DirectoryLockedSafe 'C:\TTShim'
    if ($deferredWork) { Write-CompatLog 'C:\TTShim had locked files; scheduled for deletion on reboot' }
}

Write-CompatLog 'Compat layer uninstall completed.'
if (-not $Silent) {
    Write-Host ''
    Write-Host 'Compat layer removed. Restart Weixin — its share panel falls back to the OS-provided behaviour.' -ForegroundColor Green
}
