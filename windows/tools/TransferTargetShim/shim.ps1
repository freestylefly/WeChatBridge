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

function Invoke-Native([string]$exe, [string[]]$argv) {
    & $exe @argv | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "$exe $($argv -join ' ') failed: $LASTEXITCODE" }
}

function Unlock-MetaDir {
    Invoke-Native takeown.exe @('/f', $MetaDir, '/a')
    Invoke-Native icacls.exe @($MetaDir, '/grant', '*S-1-5-32-544:(OI)(CI)F')
}

function Lock-MetaDir {
    # Owner goes back to TrustedInstaller BEFORE /restore: the restored DACL
    # may no longer grant admins the rights needed to change ownership, and
    # icacls /setowner proved unreliable about enabling SeRestorePrivilege in
    # interactive tokens (saw err 5 on a clean reinstall via console).
    Ensure-PrivType
    $e = ''
    if (-not [TTShim.Priv]::Enable('SeRestorePrivilege', [ref]$e)) { throw "privilege: $e" }
    $dir = Get-Item $MetaDir
    $sec = $dir.GetAccessControl()
    $sec.SetOwner([Security.Principal.NTAccount]$TI)
    $dir.SetAccessControl($sec)
    $acl = Join-Path $Backup 'WinMetadata.acl'
    if (Test-Path $acl) {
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
    $rule = New-Object System.Security.AccessControl.RegistryAccessRule($admins, 'FullControl',
        [System.Security.AccessControl.InheritanceFlags]::ContainerInherit,
        [System.Security.AccessControl.PropagationFlags]::None,
        [System.Security.AccessControl.AccessControlType]::Allow)
    $acl.AddAccessRule($rule)
    $k.SetAccessControl($acl)
    $k.Close()
    'grant ok'
}

function Restore-ClassRoot {
    $sddlFile = Join-Path $Backup 'ActivatableClassId.sddl'
    $k = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey('SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId',
        [Microsoft.Win32.RegistryKeyPermissionCheck]::ReadWriteSubTree,
        [System.Security.AccessControl.RegistryRights]'ReadPermissions, ChangePermissions, TakeOwnership')
    if (-not $k) { Write-Warning 'cannot reopen ActivatableClassId — ACL restore skipped'; return }
    try {
        if (Test-Path $sddlFile) {
            $sec = New-Object System.Security.AccessControl.RegistrySecurity
            $sec.SetSecurityDescriptorSddlForm((Get-Content $sddlFile -Raw).Trim())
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

$IfeoRoot = 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options'
$IfeoTargets = 'Weixin.exe', 'shareSender.exe'

function Remove-OursIfeo {
    # Strip our Debugger values only — never adopt/remove a foreign hook.
    foreach ($t in $IfeoTargets) {
        $k = Join-Path $IfeoRoot $t
        $d = (Get-ItemProperty $k -Name Debugger -ErrorAction SilentlyContinue).Debugger
        if (-not $d) { continue }
        $exe = if ($d -match '^"([^"]+)"') { $Matches[1] } elseif ($d -match '^(\S+)') { $Matches[1] } else { '' }
        if ($exe -in @("$InstallDir\WeiLaunch.exe", 'C:\TTShim\WeiLaunch.exe')) {
            Remove-ItemProperty $k -Name Debugger -Force
            "guard: IFEO $t Debugger removed"
        }
    }
}

function Remove-CompatInstall {
    # winmd -> class registrations -> files, in that order.
    Unlock-MetaDir
    try {
        foreach ($t in $Types) { Remove-Item (Join-Path $MetaDir "$Ns.$t.winmd") -Force -ErrorAction SilentlyContinue }
    } finally { Lock-MetaDir }
    if ($Activatable | Where-Object { Test-Path (Join-Path $ClassRoot "$Ns.$_") }) {
        Grant-ClassRoot
        try {
            foreach ($c in $Activatable) { Remove-Item (Join-Path $ClassRoot "$Ns.$c") -Recurse -Force -ErrorAction SilentlyContinue }
        } finally { Restore-ClassRoot }
    }
    Remove-Item $InstallDir -Recurse -Force -ErrorAction SilentlyContinue
}

switch ($Action) {
    'backup' {
        New-Item -ItemType Directory -Force $Backup | Out-Null
        # backup sits under world-writable C:\TTShim — lock it down, else any user
        # could swap the saved ACL/SDDL and have SYSTEM restore an attacker ACL
        Invoke-Native icacls.exe @($Backup, '/inheritance:r', '/grant', '*S-1-5-32-544:(OI)(CI)F', '*S-1-5-18:(OI)(CI)F')
        $acl = Join-Path $Backup 'WinMetadata.acl'
        if (-not (Test-Path $acl)) { Invoke-Native icacls.exe @($MetaDir, '/save', $acl) }
        Get-ChildItem $MetaDir | Select-Object Name, Length, LastWriteTime | Export-Csv (Join-Path $Backup 'WinMetadata.files.csv') -NoTypeInformation -Encoding utf8
        $sddl = Join-Path $Backup 'ActivatableClassId.sddl'
        if (-not (Test-Path $sddl)) { (Get-Acl $ClassRoot).Sddl | Set-Content $sddl -Encoding ascii }
        $reg = Join-Path $Backup 'ActivatableClassId.full.reg'
        if (-not (Test-Path $reg)) { Invoke-Native reg.exe @('export', 'HKLM\SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId', $reg, '/y') }
        "backup ok -> $Backup"
    }
    'install-metadata' {
        $src = Join-Path $Stage "$Ns.winmd"
        if (-not (Test-Path $src)) { throw "missing $src" }
        Unlock-MetaDir
        try {
            foreach ($t in $Types) { Copy-Item $src (Join-Path $MetaDir "$Ns.$t.winmd") -Force }
        } finally { Lock-MetaDir }
        Get-ChildItem $MetaDir -Filter "$Ns.*.winmd" | Select-Object Name, Length | Format-Table -AutoSize | Out-String
    }
    'install-class' {
        New-Item -ItemType Directory -Force $InstallDir | Out-Null
        Copy-Item (Join-Path $Stage 'TransferTargetShim.dll') $InstallDir -Force
        $dll = Join-Path $InstallDir 'TransferTargetShim.dll'
        Grant-ClassRoot
        try {
            foreach ($c in $Activatable) {
                $k = Join-Path $ClassRoot "$Ns.$c"
                if (-not (Test-Path $k)) { New-Item $k -Force | Out-Null }
                New-ItemProperty $k -Name DllPath -Value $dll -PropertyType String -Force | Out-Null
                New-ItemProperty $k -Name ActivationType -Value 0 -PropertyType DWord -Force | Out-Null
                New-ItemProperty $k -Name Threading -Value 0 -PropertyType DWord -Force | Out-Null
                New-ItemProperty $k -Name TrustLevel -Value 0 -PropertyType DWord -Force | Out-Null
            }
        } finally { Restore-ClassRoot }
        "class registration ok -> $dll"
    }
    'uninstall' {
        Remove-CompatInstall
        'uninstalled'
    }
    'guard' {
        # Boot-time watchdog (scheduled task, SYSTEM). Two self-disable paths:
        #  - OS upgraded to >=26100: the real API exists -> full removal so our
        #    registrations can never shadow it (WeiLaunch also stops patching)
        #  - binaries deleted out from under us: a dangling IFEO Debugger would
        #    brick Weixin's launch chain -> strip just the hooks
        $build = [int](Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion').CurrentBuild
        if ($build -ge 26100) {
            "guard: OS build $build >= 26100 — removing compat layer"
            Remove-OursIfeo
            Remove-CompatInstall
            Unregister-ScheduledTask -TaskName 'WeChatBridge-CompatGuard' -Confirm:$false -ErrorAction SilentlyContinue
            Remove-Item 'C:\TTShim' -Recurse -Force -ErrorAction SilentlyContinue
            'guard: removed (IFEO, classes, metadata, files, task)'
        } elseif (-not (Test-Path (Join-Path $InstallDir 'WeiLaunch.exe'))) {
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
