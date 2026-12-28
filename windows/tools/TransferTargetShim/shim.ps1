param(
    [Parameter(Mandatory)][ValidateSet('backup', 'install-metadata', 'install-class', 'uninstall', 'status', 'guard')]
    [string]$Action,
    [string]$Stage = 'C:\TTShim\stage',
    [string]$Backup = 'C:\TTShim\backup',
    [string]$InstallDir = 'C:\Program Files\TransferTargetShim'
)
$ErrorActionPreference = 'Stop'

$MetaDir = 'C:\Windows\System32\WinMetadata'
$Ns = 'Windows.ApplicationModel.DataTransfer'
$Types = 'TransferTarget', 'TransferTargetWatcher', 'TransferTargetDiscoveryOptions', 'TransferTargetChangedEventArgs', 'TransferTargetInvokeResult'
$Activatable = 'TransferTarget', 'TransferTargetWatcher', 'TransferTargetDiscoveryOptions'
$ClassRoot = 'HKLM:\SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId'
$TI = 'NT SERVICE\TrustedInstaller'
$IfeoRoot = 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options'
$IfeoTargets = 'Weixin.exe', 'shareSender.exe'

function Invoke-Native([string]$exe, [string[]]$argv) {
    & $exe @argv | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "$exe $($argv -join ' ') failed: $LASTEXITCODE" }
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
        # MOVEFILE_DELAY_UNTIL_REBOOT = 0x4
        [TTShim.FileOps]::MoveFileExW($path, $null, 4) | Out-Null
    } catch { }
}

function Copy-FileLockedSafe([string]$Source, [string]$Destination) {
    $srcFull = [IO.Path]::GetFullPath($Source)
    $dstFull = [IO.Path]::GetFullPath($Destination)
    if ([string]::Equals($srcFull, $dstFull, [StringComparison]::OrdinalIgnoreCase)) {
        return $false
    }
    $dstDir = Split-Path -Parent $dstFull
    if ($dstDir -and -not (Test-Path -LiteralPath $dstDir)) {
        New-Item -ItemType Directory -Force -Path $dstDir | Out-Null
    }
    # Best-effort sweep of previously renamed .old.* files that are no longer locked
    $leaf = [IO.Path]::GetFileName($dstFull)
    Get-ChildItem -LiteralPath $dstDir -Filter "$leaf.old.*" -File -ErrorAction SilentlyContinue | ForEach-Object {
        try { Remove-Item -LiteralPath $_.FullName -Force -ErrorAction Stop } catch { }
    }
    try {
        Copy-Item -LiteralPath $srcFull -Destination $dstFull -Force -ErrorAction Stop
        return $false
    } catch {
        if (-not (Test-Path -LiteralPath $dstFull)) { throw }
        $oldPath = "$dstFull.old.$(Get-Date -Format 'yyyyMMddHHmmss')-$PID"
        try {
            [IO.File]::Move($dstFull, $oldPath)
            Schedule-DeleteOnReboot $oldPath
            Copy-Item -LiteralPath $srcFull -Destination $dstFull -Force -ErrorAction Stop
            return $true
        } catch {
            throw "Failed to replace locked file '$dstFull': $($_.Exception.Message)"
        }
    }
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

function Unlock-MetaDir {
    Invoke-Native takeown.exe @('/f', $MetaDir, '/a')
    Invoke-Native icacls.exe @($MetaDir, '/grant', '*S-1-5-32-544:(OI)(CI)F', '*S-1-5-18:(OI)(CI)F')
}

function Lock-MetaDir {
    # Owner goes back to TrustedInstaller BEFORE /restore: the restored DACL
    # may no longer grant admins the rights needed to change ownership, and
    # icacls /setowner proved unreliable about enabling SeRestorePrivilege in
    # interactive tokens (saw err 5 on a clean reinstall via console).
    Ensure-PrivType
    $e = ''
    if (-not [TTShim.Priv]::Enable('SeRestorePrivilege', [ref]$e)) { throw "privilege: $e" }
    $dir = Get-Item -LiteralPath $MetaDir
    $sec = $dir.GetAccessControl()
    $sec.SetOwner([Security.Principal.NTAccount]$TI)
    $dir.SetAccessControl($sec)
    $acl = Join-Path $Backup 'WinMetadata.acl'
    if (Test-Path -LiteralPath $acl) {
        Invoke-Native icacls.exe @((Split-Path $MetaDir), '/restore', $acl)
    } else {
        # backup gone (e.g. user deleted C:\TTShim) — still undo our grant: drop
        # explicit ACEs back to inherited defaults rather than leaving a weakened ACL
        Write-Warning "saved ACL $acl not found — resetting $MetaDir to inherited ACLs"
        try { Invoke-Native icacls.exe @($MetaDir, '/reset') } catch { Write-Warning "icacls /reset failed: $_" }
    }
}

function Get-RegKeyPath([string]$class) { "SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId\$Ns.$class" }

function Ensure-PrivType {
    if ('TTShim.Priv' -as [type]) { return }
    # ActivatableClassId is owned by TrustedInstaller; take ownership of the parent key just long enough to add subkeys.
    Add-Type -Namespace TTShim -Name Priv -MemberDefinition @'
[DllImport("advapi32.dll", SetLastError=true)] public static extern bool OpenProcessToken(IntPtr h, uint acc, out IntPtr tok);
[DllImport("advapi32.dll", SetLastError=true, CharSet=CharSet.Unicode)] public static extern bool LookupPrivilegeValue(string sys, string name, out long luid);
[StructLayout(LayoutKind.Sequential, Pack=4)] public struct TP { public int Count; public long Luid; public int Attr; }
[DllImport("advapi32.dll", SetLastError=true)] public static extern bool AdjustTokenPrivileges(IntPtr tok, bool dis, ref TP n, int len, IntPtr p, IntPtr r);
[DllImport("kernel32.dll")] public static extern IntPtr GetCurrentProcess();
[DllImport("kernel32.dll", SetLastError=true)] public static extern int GetLastErrorPublic();
public static bool Enable(string name, out string err) {
  err = "";
  IntPtr t; if (!OpenProcessToken(GetCurrentProcess(), 0x28, out t)) { err = "OpenProcessToken"; return false; }
  long l; if (!LookupPrivilegeValue(null, name, out l)) { err = "LookupPrivilegeValue " + name; return false; }
  var tp = new TP { Count = 1, Luid = l, Attr = 2 };
  if (!AdjustTokenPrivileges(t, false, ref tp, 0, IntPtr.Zero, IntPtr.Zero)) { err = "AdjustTokenPrivileges"; return false; }
  int gle = System.Runtime.InteropServices.Marshal.GetLastWin32Error();
  if (gle == 1300) { err = "privilege not held: " + name; return false; }
  return true;
}
'@ -ErrorAction Stop
}

function Grant-ClassRoot {
    Ensure-PrivType
    $e = ''
    if (-not [TTShim.Priv]::Enable('SeTakeOwnershipPrivilege', [ref]$e)) { throw "privilege: $e" }
    if (-not [TTShim.Priv]::Enable('SeRestorePrivilege', [ref]$e)) { throw "privilege: $e" }
    $admins = New-Object System.Security.Principal.SecurityIdentifier('S-1-5-32-544')
    $system = New-Object System.Security.Principal.SecurityIdentifier('S-1-5-18')
    $keyPath = 'SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId'
    $k = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($keyPath,
        [Microsoft.Win32.RegistryKeyPermissionCheck]::ReadWriteSubTree, [System.Security.AccessControl.RegistryRights]::TakeOwnership)
    if (-not $k) { throw "cannot open $keyPath for TakeOwnership" }
    $acl = $k.GetAccessControl([System.Security.AccessControl.AccessControlSections]::None)
    $acl.SetOwner($admins)
    $k.SetAccessControl($acl)
    $k.Close()
    "owner before grant: $((Get-Acl "HKLM:\$keyPath").Owner)"
    $k = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($keyPath,
        [Microsoft.Win32.RegistryKeyPermissionCheck]::ReadWriteSubTree, [System.Security.AccessControl.RegistryRights]::ChangePermissions)
    if (-not $k) { throw "cannot open $keyPath for ChangePermissions" }
    $acl = $k.GetAccessControl()
    foreach ($sid in @($admins, $system)) {
        $rule = New-Object System.Security.AccessControl.RegistryAccessRule($sid, 'FullControl',
            [System.Security.AccessControl.InheritanceFlags]::ContainerInherit,
            [System.Security.AccessControl.PropagationFlags]::None,
            [System.Security.AccessControl.AccessControlType]::Allow)
        $acl.AddAccessRule($rule)
    }
    $k.SetAccessControl($acl)
    $k.Close()
    'grant ok'
}

function Restore-ClassRoot {
    Ensure-PrivType
    $e = ''
    [TTShim.Priv]::Enable('SeRestorePrivilege', [ref]$e) | Out-Null
    $sddlFile = Join-Path $Backup 'ActivatableClassId.sddl'
    $k = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey('SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId',
        [Microsoft.Win32.RegistryKeyPermissionCheck]::ReadWriteSubTree,
        [System.Security.AccessControl.RegistryRights]'ReadPermissions, ChangePermissions, TakeOwnership')
    if (-not $k) { Write-Warning 'cannot reopen ActivatableClassId — ACL restore skipped'; return }
    try {
        if (Test-Path -LiteralPath $sddlFile) {
            $sec = New-Object System.Security.AccessControl.RegistrySecurity
            $sec.SetSecurityDescriptorSddlForm((Get-Content -LiteralPath $sddlFile -Raw).Trim())
            $k.SetAccessControl($sec)
        } else {
            # backup gone — best effort: hand ownership back to TrustedInstaller.
            # The admin grant ACE stays behind; warn loudly instead of guessing a DACL.
            Write-Warning "saved SDDL $sddlFile not found — restoring owner to $TI only; review ACLs on HKLM\SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId manually"
            try {
                $sec = $k.GetAccessControl()
                $sec.SetOwner((New-Object System.Security.Principal.NTAccount $TI))
                $k.SetAccessControl($sec)
            } catch { Write-Warning "owner restore failed: $_" }
        }
    } finally { $k.Close() }
}

# 'arm64' = ARM64 host running x64 WeChat under emulation (only the class
# registration is repointed); 'x64' = the legacy full layer. install-state.json
# wins over CPU sniffing because it also tells us what was actually installed.
function Get-InstallMode {
    $st = Join-Path $InstallDir 'install-state.json'
    if (Test-Path -LiteralPath $st) {
        try { $m = (Get-Content -LiteralPath $st -Raw -ErrorAction Stop | ConvertFrom-Json).mode; if ($m) { return $m } } catch { }
    }
    $cpuArch = (Get-CimInstance Win32_Processor -ErrorAction SilentlyContinue | Select-Object -First 1).Architecture
    if ($cpuArch -eq 12) { return 'arm64' }
    if ($null -eq $cpuArch -and [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture -eq [System.Runtime.InteropServices.Architecture]::Arm64) {
        return 'arm64'
    }
    return 'x64'
}

function Test-OsProvidesNativeApi {
    $cv = Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion'
    $build = [int]$cv.CurrentBuild
    $ubr = if ($null -ne $cv.UBR) { [int]$cv.UBR } else { 0 }
    $hasNativeDll = Test-Path -LiteralPath (Join-Path $env:WINDIR 'System32\TransferTargets.dll')
    return ($build -gt 26100 -or ($build -eq 26100 -and $ubr -ge 7015)) -and $hasNativeDll
}

# The 3 class keys pre-exist on >=26100, owned by TrustedInstaller — the parent
# grant from Grant-ClassRoot does not reach them. Take over a single key just
# long enough to write; returns the original SDDL for Restore-KeyAcl.
function Take-OwnKey([string]$subKeyPath) {
    Ensure-PrivType
    $e = ''
    [TTShim.Priv]::Enable('SeTakeOwnershipPrivilege', [ref]$e) | Out-Null
    [TTShim.Priv]::Enable('SeRestorePrivilege', [ref]$e) | Out-Null
    $admins = New-Object Security.Principal.SecurityIdentifier 'S-1-5-32-544'
    $system = New-Object Security.Principal.SecurityIdentifier 'S-1-5-18'
    $k = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($subKeyPath,
        [Microsoft.Win32.RegistryKeyPermissionCheck]::ReadWriteSubTree,
        [System.Security.AccessControl.RegistryRights]::TakeOwnership)
    if (-not $k) { throw "cannot open $subKeyPath for TakeOwnership" }
    $sddl = $k.GetAccessControl().Sddl
    $acl = $k.GetAccessControl([System.Security.AccessControl.AccessControlSections]::None)
    $acl.SetOwner($admins)
    $k.SetAccessControl($acl); $k.Close()
    $k = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($subKeyPath,
        [Microsoft.Win32.RegistryKeyPermissionCheck]::ReadWriteSubTree,
        [System.Security.AccessControl.RegistryRights]::ChangePermissions)
    if ($k) {
        $acl = $k.GetAccessControl()
        foreach ($sid in @($admins, $system)) {
            $rule = New-Object Security.AccessControl.RegistryAccessRule($sid, 'FullControl',
                [Security.AccessControl.InheritanceFlags]::ContainerInherit,
                [Security.AccessControl.PropagationFlags]::None,
                [Security.AccessControl.AccessControlType]::Allow)
            $acl.AddAccessRule($rule)
        }
        $k.SetAccessControl($acl); $k.Close()
    }
    return $sddl
}

function Restore-KeyAcl([string]$subKeyPath, [string]$sddl) {
    if (-not $sddl) { return }
    Ensure-PrivType
    $e = ''
    [TTShim.Priv]::Enable('SeRestorePrivilege', [ref]$e) | Out-Null
    [TTShim.Priv]::Enable('SeTakeOwnershipPrivilege', [ref]$e) | Out-Null
    $k = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($subKeyPath,
        [Microsoft.Win32.RegistryKeyPermissionCheck]::ReadWriteSubTree,
        [System.Security.AccessControl.RegistryRights]'ReadPermissions, ChangePermissions, TakeOwnership')
    if (-not $k) { Write-Warning "cannot reopen $subKeyPath — ACL restore skipped"; return }
    try {
        $sec = New-Object Security.AccessControl.RegistrySecurity
        $sec.SetSecurityDescriptorSddlForm($sddl)
        $k.SetAccessControl($sec)
    } finally { $k.Close() }
}

# ARM64 mode bookkeeping: which values each class key originally had, so
# uninstall/guard-cleanup can restore them exactly (incl. REG_EXPAND_SZ).
$Arm64ClassBackup = Join-Path $Backup 'classes-arm64.json'
$ClassValues = 'DllPath', 'ActivationType', 'Threading', 'TrustLevel'

function Save-ClassValues([string]$regPsPath) {
    $saved = [ordered]@{}
    $item = Get-Item $regPsPath
    $prop = Get-ItemProperty $regPsPath
    foreach ($n in $ClassValues) {
        if ($null -ne $prop.$n) { $saved[$n] = [ordered]@{ v = $prop.$n; k = $item.GetValueKind($n).ToString() } }
    }
    return $saved
}

function Restore-ClassValues([string]$subKeyPath, $saved) {
    $k = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($subKeyPath, $true)
    try {
        foreach ($n in $ClassValues) {
            if ($saved -and $null -ne $saved.$n) {
                $kind = [Microsoft.Win32.RegistryValueKind]($saved.$n.k)
                $v = if ($kind -eq 'DWord') { [int]$saved.$n.v } else { $saved.$n.v }
                $k.SetValue($n, $v, $kind)
            } else {
                $k.DeleteValue($n, $false)
            }
        }
    } finally { $k.Close() }
}

function Get-KnownLauncherPaths {
    $paths = @(
        (Join-Path $InstallDir 'WeiLaunch.exe'),
        'C:\Program Files\TransferTargetShim\WeiLaunch.exe',
        'C:\TTShim\WeiLaunch.exe'
    )
    return $paths | Select-Object -Unique
}

function Remove-OursIfeo {
    # Strip our Debugger values only — never adopt/remove a foreign hook.
    $ours = Get-KnownLauncherPaths
    foreach ($t in $IfeoTargets) {
        $k = Join-Path $IfeoRoot $t
        $d = (Get-ItemProperty $k -Name Debugger -ErrorAction SilentlyContinue).Debugger
        if (-not $d) { continue }
        $exe = if ($d -match '^"([^"]+)"') { $Matches[1] } elseif ($d -match '^(\S+)') { $Matches[1] } else { '' }
        if ($ours -contains $exe) {
            Remove-ItemProperty $k -Name Debugger -Force -ErrorAction SilentlyContinue
            "guard: IFEO $t Debugger removed"
        }
    }
}

function Remove-CompatInstall {
    # winmd -> class registrations -> files, in that order.
    $mode = Get-InstallMode
    $osHasNative = Test-OsProvidesNativeApi
    if ($mode -ne 'arm64' -and -not $osHasNative) {
        $existingWinmds = @($Types | Where-Object { Test-Path -LiteralPath (Join-Path $MetaDir "$Ns.$_.winmd") })
        if ($existingWinmds.Count -gt 0) {
            Unlock-MetaDir
            try {
                foreach ($t in $existingWinmds) {
                    Remove-Item -LiteralPath (Join-Path $MetaDir "$Ns.$t.winmd") -Force -ErrorAction SilentlyContinue
                }
            } finally { Lock-MetaDir }
        }
    }
    if ($mode -eq 'arm64') {
        # the class keys pre-date us — restore each one's original values and
        # ACL instead of deleting the key (that would remove the OS's own
        # registration). Falls back to pointing DllPath at the in-box DLL when
        # the install-time snapshot is missing.
        $saved = $null
        if (Test-Path -LiteralPath $Arm64ClassBackup) { try { $saved = Get-Content -LiteralPath $Arm64ClassBackup -Raw | ConvertFrom-Json } catch { } }
        foreach ($c in $Activatable) {
            $sub = Get-RegKeyPath $c
            if (-not (Test-Path "HKLM:\$sub")) { continue }
            $origSddl = Take-OwnKey $sub
            $wantSddl = if ($saved -and $saved.$c -and $saved.$c.sddl) { $saved.$c.sddl } else { $origSddl }
            try {
                if ($saved -and $saved.$c -and $saved.$c.vals) {
                    Restore-ClassValues $sub $saved.$c.vals
                } else {
                    $k2 = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($sub, $true)
                    try { $k2.SetValue('DllPath', '%SystemRoot%\system32\TransferTargets.dll', [Microsoft.Win32.RegistryValueKind]::ExpandString) }
                    finally { $k2.Close() }
                }
            }
            finally { Restore-KeyAcl $sub $wantSddl }
        }
    }
    else {
        # On x64, only remove/restore class keys whose DllPath actually points to TransferTargetShim.dll.
        # On >=26100.7015 with native TransferTargets.dll, restore DllPath to the in-box DLL instead of deleting!
        $shimClasses = @($Activatable | Where-Object {
            $k = Join-Path $ClassRoot "$Ns.$_"
            if (-not (Test-Path $k)) { return $false }
            $dp = (Get-ItemProperty $k -Name DllPath -ErrorAction SilentlyContinue).DllPath
            return $dp -and ([IO.Path]::GetFileName($dp) -ieq 'TransferTargetShim.dll')
        })
        if ($shimClasses.Count -gt 0) {
            Grant-ClassRoot
            try {
                foreach ($c in $shimClasses) {
                    $sub = Get-RegKeyPath $c
                    if ($osHasNative) {
                        $origSddl = Take-OwnKey $sub
                        try {
                            $k2 = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($sub, $true)
                            try { $k2.SetValue('DllPath', '%SystemRoot%\system32\TransferTargets.dll', [Microsoft.Win32.RegistryValueKind]::ExpandString) }
                            finally { $k2.Close() }
                        } finally { Restore-KeyAcl $sub $origSddl }
                    } else {
                        try { Take-OwnKey $sub | Out-Null } catch { }
                        Remove-Item (Join-Path $ClassRoot "$Ns.$c") -Recurse -Force -ErrorAction SilentlyContinue
                    }
                }
            } finally { Restore-ClassRoot }
        }
    }
    $deferred = Remove-DirectoryLockedSafe $InstallDir
    if ($deferred) {
        'uninstall: locked files scheduled for deletion on reboot'
    }
}

switch ($Action) {
    'backup' {
        New-Item -ItemType Directory -Force $Backup | Out-Null
        # backup sits under world-writable C:\TTShim — lock it down, else any user
        # could swap the saved ACL/SDDL and have SYSTEM restore an attacker ACL
        Invoke-Native icacls.exe @($Backup, '/inheritance:r', '/grant', '*S-1-5-32-544:(OI)(CI)F', '*S-1-5-18:(OI)(CI)F')
        $acl = Join-Path $Backup 'WinMetadata.acl'
        if (-not (Test-Path -LiteralPath $acl)) { Invoke-Native icacls.exe @($MetaDir, '/save', $acl) }
        Get-ChildItem $MetaDir | Select-Object Name, Length, LastWriteTime | Export-Csv (Join-Path $Backup 'WinMetadata.files.csv') -NoTypeInformation -Encoding utf8
        $sddl = Join-Path $Backup 'ActivatableClassId.sddl'
        if (-not (Test-Path -LiteralPath $sddl)) { (Get-Acl $ClassRoot).Sddl | Set-Content -LiteralPath $sddl -Encoding ascii }
        $reg = Join-Path $Backup 'ActivatableClassId.full.reg'
        if (-not (Test-Path -LiteralPath $reg)) { Invoke-Native reg.exe @('export', 'HKLM\SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId', $reg, '/y') }
        "backup ok -> $Backup"
    }
    'install-metadata' {
        $src = Join-Path $Stage "$Ns.winmd"
        if (-not (Test-Path -LiteralPath $src)) { throw "missing $src" }
        Unlock-MetaDir
        try {
            foreach ($t in $Types) { Copy-Item -LiteralPath $src -Destination (Join-Path $MetaDir "$Ns.$t.winmd") -Force }
        } finally { Lock-MetaDir }
        Get-ChildItem $MetaDir -Filter "$Ns.*.winmd" | Select-Object Name, Length | Format-Table -AutoSize | Out-String
    }
    'install-class' {
        New-Item -ItemType Directory -Force $InstallDir | Out-Null
        $dll = Join-Path $InstallDir 'TransferTargetShim.dll'
        $deferredReplace = Copy-FileLockedSafe (Join-Path $Stage 'TransferTargetShim.dll') $dll
        $mode = Get-InstallMode
        $orig = @{}
        Grant-ClassRoot
        try {
            foreach ($c in $Activatable) {
                $k = Join-Path $ClassRoot "$Ns.$c"
                $sub = Get-RegKeyPath $c
                $sddl = $null
                if (-not (Test-Path $k)) {
                    New-Item $k -Force | Out-Null
                } else {
                    # Pre-existing key (ARM64 >=26100, or partial 26100 builds / reinstalls):
                    # take ownership before writing so TrustedInstaller ACLs never cause AccessDenied.
                    if ($mode -eq 'arm64') {
                        # ('vals' not 'values' — Hashtable.Values would shadow it)
                        $orig[$c] = [ordered]@{ sddl = ''; vals = (Save-ClassValues $k) }
                        $orig[$c].sddl = Take-OwnKey $sub
                        $sddl = $orig[$c].sddl
                    } else {
                        $sddl = Take-OwnKey $sub
                    }
                }
                try {
                    # keep a pre-existing DllPath's kind (REG_EXPAND_SZ) so the
                    # restored system registration stays byte-faithful
                    $dllKind = if ($orig[$c] -and $orig[$c].vals.DllPath) { $orig[$c].vals.DllPath.k } else { 'String' }
                    New-ItemProperty $k -Name DllPath -Value $dll -PropertyType $dllKind -Force | Out-Null
                    New-ItemProperty $k -Name ActivationType -Value 0 -PropertyType DWord -Force | Out-Null
                    New-ItemProperty $k -Name Threading -Value 0 -PropertyType DWord -Force | Out-Null
                    New-ItemProperty $k -Name TrustLevel -Value 0 -PropertyType DWord -Force | Out-Null
                } finally {
                    if ($sddl) { Restore-KeyAcl $sub $sddl }
                }
            }
            if ($mode -eq 'arm64') { $orig | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $Arm64ClassBackup -Encoding UTF8 }
        } finally { Restore-ClassRoot }
        if ($deferredReplace) {
            "class registration ok -> $dll (previous locked DLL scheduled for reboot cleanup)"
        } else {
            "class registration ok -> $dll"
        }
    }
    'uninstall' {
        Remove-CompatInstall
        'uninstalled'
    }
    'guard' {
        # Boot-time watchdog (scheduled task, SYSTEM). Modes:
        #  x64   - OS upgraded to >=26100.7015 with TransferTargets.dll: the real API
        #          exists -> full removal so our registrations can never shadow it;
        #          binaries deleted -> strip just the dangling IFEO hooks (a dead
        #          Debugger would brick Weixin's launch chain)
        #  ARM64 - the layer IS the fix (x64 WeChat can never load the ARM64
        #          system DLL), so >=26100 does NOT self-remove; instead heal
        #          the class registration if an OS update rewrote it, and
        #          clean up if the binaries were deleted
        $mode = Get-InstallMode
        if ($mode -eq 'arm64') {
            $dll = Join-Path $InstallDir 'TransferTargetShim.dll'
            if (-not (Test-Path -LiteralPath $dll)) {
                "guard: shim binary missing under $InstallDir — restoring original class registrations"
                Remove-CompatInstall
                Unregister-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -Confirm:$false -ErrorAction SilentlyContinue
                Remove-DirectoryLockedSafe 'C:\TTShim' | Out-Null
            } else {
                $stale = @($Activatable | Where-Object {
                    (Get-ItemProperty (Join-Path $ClassRoot "$Ns.$_") -Name DllPath -ErrorAction SilentlyContinue).DllPath -ne $dll
                })
                if ($stale) {
                    Grant-ClassRoot
                    try {
                        foreach ($c in $stale) {
                            $sub = Get-RegKeyPath $c
                            $sddl = Take-OwnKey $sub
                            try {
                                $k = Join-Path $ClassRoot "$Ns.$c"
                                New-ItemProperty $k -Name DllPath -Value $dll -PropertyType ExpandString -Force | Out-Null
                                New-ItemProperty $k -Name ActivationType -Value 0 -PropertyType DWord -Force | Out-Null
                                New-ItemProperty $k -Name Threading -Value 0 -PropertyType DWord -Force | Out-Null
                                New-ItemProperty $k -Name TrustLevel -Value 0 -PropertyType DWord -Force | Out-Null
                            } finally { Restore-KeyAcl $sub $sddl }
                        }
                    } finally { Restore-ClassRoot }
                    "guard: healed class registration ($($stale -join ', '))"
                } else { 'guard: healthy' }
            }
        } elseif (Test-OsProvidesNativeApi) {
            "guard: OS provides native TransferTargets.dll — removing compat layer"
            Remove-OursIfeo
            Remove-CompatInstall
            Unregister-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -Confirm:$false -ErrorAction SilentlyContinue
            Remove-DirectoryLockedSafe 'C:\TTShim' | Out-Null
            'guard: removed (IFEO, classes, metadata, files, task)'
        } elseif (-not (Test-Path -LiteralPath (Join-Path $InstallDir 'WeiLaunch.exe'))) {
            Write-Warning "guard: WeiLaunch.exe missing under $InstallDir — removing dangling IFEO hooks"
            Remove-OursIfeo
        } else {
            'guard: healthy'
        }
    }
    'status' {
        '--- metadata ---'
        Get-ChildItem $MetaDir -Filter "$Ns.*.winmd" -ErrorAction SilentlyContinue | ForEach-Object Name
        '--- WinMetadata owner ---'
        (Get-Acl $MetaDir).Owner
        '--- classes ---'
        foreach ($c in $Activatable) {
            $k = Join-Path $ClassRoot "$Ns.$c"
            '{0,-34} {1}' -f $c, $(if (Test-Path $k) { (Get-ItemProperty $k).DllPath } else { '-' })
        }
        '--- ActivatableClassId owner ---'
        (Get-Acl $ClassRoot).Owner
        '--- watchdog task ---'
        (Get-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -ErrorAction SilentlyContinue).State
    }
}
