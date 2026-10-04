param(
    [Parameter(Mandatory)][ValidateSet('backup', 'install-metadata', 'install-class', 'uninstall', 'status')]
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
    $acl = Join-Path $Backup 'WinMetadata.acl'
    Invoke-Native icacls.exe @((Split-Path $MetaDir), '/restore', $acl)
    Invoke-Native icacls.exe @($MetaDir, '/setowner', $TI)
}

function Get-RegKeyPath([string]$class) { "SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId\$Ns.$class" }

function Grant-ClassRoot {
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
    $acl = Get-Content (Join-Path $Backup 'ActivatableClassId.sddl') -Raw
    $k = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey('SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId',
        [Microsoft.Win32.RegistryKeyPermissionCheck]::ReadWriteSubTree,
        [System.Security.AccessControl.RegistryRights]'ChangePermissions, TakeOwnership')
    $sec = New-Object System.Security.AccessControl.RegistrySecurity
    $sec.SetSecurityDescriptorSddlForm($acl.Trim())
    $k.SetAccessControl($sec); $k.Close()
}

switch ($Action) {
    'backup' {
        New-Item -ItemType Directory -Force $Backup | Out-Null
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
        'uninstalled'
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
    }
}
