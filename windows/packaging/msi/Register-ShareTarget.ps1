[CmdletBinding()]
param(
    [string]$InstallRoot,
    [switch]$TrustCertificateOnly,
    [switch]$CertificateTrustPrepared,
    [switch]$RemoveCertificateOnly,
    [switch]$ValidateLocationOnly
)

$ErrorActionPreference = 'Stop'

function Resolve-LongPath([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) { return $path }
    if (-not ([System.Management.Automation.PSTypeName]'WeChatBridgePathNative').Type) {
        Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public static class WeChatBridgePathNative {
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    public static extern uint GetLongPathNameW(string lpszShortPath, StringBuilder lpszLongPath, uint cchBuffer);
}
'@
    }
    $buffer = New-Object System.Text.StringBuilder 32768
    $len = [WeChatBridgePathNative]::GetLongPathNameW($path, $buffer, [uint32]$buffer.Capacity)
    if ($len -gt 0 -and $len -lt $buffer.Capacity) {
        return $buffer.ToString()
    }
    return $path
}

function Resolve-NormalizedInstallRoot([string]$rawPath) {
    if ([string]::IsNullOrWhiteSpace($rawPath)) {
        $rawPath = Split-Path -Parent $MyInvocation.MyCommand.Path
    }
    $cleaned = $rawPath.Trim().Trim('"')
    $full = [IO.Path]::GetFullPath($cleaned)
    if ($full -notmatch '^\\\\') {
        $full = Resolve-LongPath $full
    }
    $trimmed = $full.TrimEnd('\', '/')
    if ($trimmed -match '^[A-Za-z]:$') {
        return $trimmed + '\'
    }
    return $trimmed
}

function Format-QuotedPathArg([string]$path) {
    # Windows command-line parsing treats a trailing \" as a literal quote,
    # eating the closing delimiter (e.g. -InstallRoot "D:\"). Appending '.'
    # preserves the same directory while keeping the closing quote intact.
    if ($path.EndsWith('\')) { return $path + '.' }
    return $path
}

function Test-IsDriveRoot([string]$path) {
    $root = [IO.Path]::GetPathRoot($path)
    if ([string]::IsNullOrEmpty($root)) { return $false }
    return [string]::Equals($root.TrimEnd('\'), $path.TrimEnd('\'), [StringComparison]::OrdinalIgnoreCase)
}

function Assert-AppxExternalLocationSupported([string]$path) {
    if ($path -match '^\\\\') {
        throw "Install location '$path' is a UNC/network path. Windows MSIX sparse-package registration requires a local NTFS drive."
    }
    $root = [IO.Path]::GetPathRoot($path)
    if ([string]::IsNullOrEmpty($root) -or $root -notmatch '^[A-Za-z]:\\$') {
        throw "Install location '$path' must be on a local NTFS drive (for example C:\ or D:\)."
    }
    $drive = [IO.DriveInfo]::new($root)
    if (-not $drive.IsReady) {
        throw "Target drive '$root' is not ready for installation."
    }
    if ($drive.DriveType -eq [IO.DriveType]::Network) {
        throw "Install location '$path' is on a network drive ($root). Windows MSIX sparse-package registration requires a local NTFS drive."
    }
    if (-not [string]::Equals($drive.DriveFormat, 'NTFS', [StringComparison]::OrdinalIgnoreCase)) {
        throw "Target drive '$root' uses $($drive.DriveFormat) instead of NTFS. Windows MSIX sparse-package registration requires an NTFS volume."
    }
    return [pscustomobject]@{
        DriveRoot   = $root
        DriveType   = $drive.DriveType.ToString()
        DriveFormat = $drive.DriveFormat
    }
}

function Ensure-SidReadExecuteOnDirectory([string]$directoryPath, [string]$sidValue) {
    $sid = [Security.Principal.SecurityIdentifier]::new($sidValue)
    $acl = [IO.Directory]::GetAccessControl($directoryPath)
    $desiredRights = [Security.AccessControl.FileSystemRights]::ReadAndExecute
    $desiredInherit = [Security.AccessControl.InheritanceFlags]::ContainerInherit -bor [Security.AccessControl.InheritanceFlags]::ObjectInherit
    $hasRule = $false
    foreach ($rule in $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
        if ($rule.IdentityReference -eq $sid -and
            $rule.AccessControlType -eq [Security.AccessControl.AccessControlType]::Allow -and
            (($rule.FileSystemRights -band $desiredRights) -eq $desiredRights) -and
            (($rule.InheritanceFlags -band $desiredInherit) -eq $desiredInherit)) {
            $hasRule = $true
            break
        }
    }
    if (-not $hasRule) {
        $accessRule = [Security.AccessControl.FileSystemAccessRule]::new(
            $sid,
            $desiredRights,
            $desiredInherit,
            [Security.AccessControl.PropagationFlags]::None,
            [Security.AccessControl.AccessControlType]::Allow)
        $acl.AddAccessRule($accessRule)
        [IO.Directory]::SetAccessControl($directoryPath, $acl)
        return $true
    }
    return $false
}

function Ensure-SidReadExecuteOnFile([string]$filePath, [string]$sidValue) {
    $sid = [Security.Principal.SecurityIdentifier]::new($sidValue)
    $acl = [IO.File]::GetAccessControl($filePath)
    $desiredRights = [Security.AccessControl.FileSystemRights]::ReadAndExecute
    foreach ($rule in $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
        if ($rule.IdentityReference -eq $sid -and
            $rule.AccessControlType -eq [Security.AccessControl.AccessControlType]::Allow -and
            (($rule.FileSystemRights -band $desiredRights) -eq $desiredRights)) {
            return $false
        }
    }
    $accessRule = [Security.AccessControl.FileSystemAccessRule]::new(
        $sid,
        $desiredRights,
        [Security.AccessControl.AccessControlType]::Allow)
    $acl.AddAccessRule($accessRule)
    [IO.File]::SetAccessControl($filePath, $acl)
    return $true
}

function Ensure-ExternalLocationPermissions([string]$path) {
    # Windows Shell / AppContainer hosts (S-1-15-2-1, ALL APPLICATION PACKAGES)
    # and AppXSvc (S-1-5-18, SYSTEM) resolve manifest assets and resources.pri
    # from the external location. User-created folders on non-C drives often
    # lack S-1-15-2-1 read/execute rights. Never touch bare drive root ACLs.
    if (Test-IsDriveRoot $path) {
        Log "skip ACL adjustment on bare drive root: $path"
        return $false
    }
    if (-not (Test-Path -LiteralPath $path -PathType Container)) {
        return $false
    }
    $changed = $false
    try {
        if (Ensure-SidReadExecuteOnDirectory $path 'S-1-15-2-1') {
            Log "granted S-1-15-2-1 (ALL APPLICATION PACKAGES) RX on $path"
            $changed = $true
        }
        if (Ensure-SidReadExecuteOnDirectory $path 'S-1-5-18') {
            Log "granted S-1-5-18 (SYSTEM) RX on $path"
            $changed = $true
        }
        $assetsDir = Join-Path $path 'Assets'
        if (Test-Path -LiteralPath $assetsDir -PathType Container) {
            if (Ensure-SidReadExecuteOnDirectory $assetsDir 'S-1-15-2-1') {
                Log "granted S-1-15-2-1 RX on $assetsDir"
                $changed = $true
            }
        }
        $priFile = Join-Path $path 'resources.pri'
        if (Test-Path -LiteralPath $priFile -PathType Leaf) {
            if (Ensure-SidReadExecuteOnFile $priFile 'S-1-15-2-1') {
                Log "granted S-1-15-2-1 RX on $priFile"
                $changed = $true
            }
        }
    }
    catch {
        Log "warning: best-effort ACL check/repair on $path failed: $($_.Exception.Message)"
    }
    return $changed
}

if (-not $InstallRoot) {
    $InstallRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
}
$InstallRoot = Resolve-NormalizedInstallRoot $InstallRoot
$logDirectory = Join-Path $env:LOCALAPPDATA 'WeChatBridge\Logs\Install'
New-Item -ItemType Directory -Path $logDirectory -Force | Out-Null
$log = Join-Path $logDirectory ("register-sharetarget-{0}-{1}.log" -f (Get-Date -Format 'yyyyMMdd-HHmmss'), $PID)

function Log([string]$m) {
    Add-Content -Path $log -Value ("{0:O} {1}" -f [DateTimeOffset]::UtcNow, $m)
}

try {
    Log "user=$([Security.Principal.WindowsIdentity]::GetCurrent().User.Value) installRoot=$InstallRoot trustOnly=$TrustCertificateOnly certPrepared=$CertificateTrustPrepared removeOnly=$RemoveCertificateOnly validateOnly=$ValidateLocationOnly"
    if ($ValidateLocationOnly) {
        $volume = Assert-AppxExternalLocationSupported $InstallRoot
        $aclChanged = Ensure-ExternalLocationPermissions $InstallRoot
        $result = [ordered]@{
            InstallRoot          = $InstallRoot
            QuotedInstallRootArg = (Format-QuotedPathArg $InstallRoot)
            DriveRoot            = $volume.DriveRoot
            DriveType            = $volume.DriveType
            DriveFormat          = $volume.DriveFormat
            IsDriveRoot          = (Test-IsDriveRoot $InstallRoot)
            PermissionsEnsured   = $true
            AclModified          = $aclChanged
        }
        Write-Output ($result | ConvertTo-Json -Compress)
        exit 0
    }
    $msix = Join-Path $InstallRoot 'WeChatBridge.ShareTarget.msix'
    $certDir = Join-Path $InstallRoot 'certs'

    function Test-IsAdmin {
        $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
        return ([Security.Principal.WindowsPrincipal]$identity).IsInRole(
            [Security.Principal.WindowsBuiltInRole]::Administrator)
    }

    $leafCer = Join-Path $certDir 'WeChatBridge.Windows.Dev.cer'
    $rootCer = Join-Path $certDir 'WeChatBridge.Windows.Dev.Root.cer'

    # The build pins the expected thumbprints next to the .cer payloads. When the
    # pin file exists, a payload that does not match it is refuse-to-touch —
    # certificate trust must never be established for bytes the build did not attest.
    $expectedThumbprints = @{}
    $pin = Join-Path $certDir 'fingerprints.json'
    if (Test-Path -LiteralPath $pin) {
        $pins = Get-Content -LiteralPath $pin -Raw | ConvertFrom-Json
        if ($pins.leaf) { $expectedThumbprints['leaf'] = "$($pins.leaf)".ToUpperInvariant() }
        if ($pins.root) { $expectedThumbprints['root'] = "$($pins.root)".ToUpperInvariant() }
    }
    function Open-PinnedCertificate([string]$file, [string]$slot) {
        $cert = [Security.Cryptography.X509Certificates.X509Certificate2]::new($file)
        if ($expectedThumbprints.ContainsKey($slot) -and
            $cert.Thumbprint -ne $expectedThumbprints[$slot]) {
            $cert.Dispose()
            throw "Certificate payload does not match the build-attested fingerprint: $file"
        }
        return $cert
    }

    # Leaf-only trust: Appx deployment accepts a leaf placed directly in
    # LocalMachine\TrustedPeople regardless of its chain root (verified on
    # 26100 — both Get-AuthenticodeSignature and Add-AppxPackage honour it).
    # The machine Root store is never touched: importing our own CA there
    # would widen code-signing trust for everything that CA ever signs, and
    # root-store writes are exactly what endpoint protection flags hardest.
    function Test-ChainTrusted([Security.Cryptography.X509Certificates.X509Certificate2]$cert) {
        $chain = New-Object Security.Cryptography.X509Certificates.X509Chain
        $chain.ChainPolicy.RevocationMode = 'NoCheck'
        try { return $chain.Build($cert) } finally { $chain.Dispose() }
    }

    if ($TrustCertificateOnly) {
        if (-not (Test-IsAdmin)) { throw 'Certificate trust requires administrator privileges.' }
        if (-not (Test-Path -LiteralPath $leafCer)) { throw 'The public signing certificate is missing.' }
        $leaf = Open-PinnedCertificate $leafCer 'leaf'
        try {
            # A publicly-chained signer (e.g. SignPath) needs no store write at all.
            if (-not (Test-ChainTrusted $leaf)) {
                Import-Certificate -FilePath $leafCer -CertStoreLocation Cert:\LocalMachine\TrustedPeople -Confirm:$false | Out-Null
                Log "trusted leaf $($leaf.Thumbprint) in LocalMachine\TrustedPeople"
            } else {
                Log "leaf $($leaf.Thumbprint) already chains to a trusted root — no import"
            }
        }
        finally { $leaf.Dispose() }
        exit 0
    }

    if ($RemoveCertificateOnly) {
        if (-not (Test-IsAdmin)) { throw 'Certificate removal requires administrator privileges.' }
        # Trust is machine-wide and shared between users: when the last
        # uninstaller runs, this CA fires after their package was removed —
        # any remaining registration belongs to someone still using the app.
        $remainingUsers = @(Get-AppxPackage -AllUsers -Name 'WeChatBridge.Windows.ShareTarget' -ErrorAction SilentlyContinue)
        if ($remainingUsers.Count -gt 0) {
            Log "skip certificate removal: share package still registered for $($remainingUsers.Count) user(s)"
            exit 0
        }
        # Delete by exact build-attested thumbprint only — never by subject name,
        # which other software could share or spoof. Each payload cert is swept
        # from every store any generation could have used: current installs put
        # the leaf in TrustedPeople; the oldest flow placed the root there too,
        # and the 1.0.x–1.1.x installers imported the root into LocalMachine\Root.
        foreach ($pair in @(
            @{ File = $leafCer; Stores = @('Cert:\LocalMachine\TrustedPeople', 'Cert:\LocalMachine\Root'); Slot = 'leaf' },
            @{ File = $rootCer; Stores = @('Cert:\LocalMachine\Root', 'Cert:\LocalMachine\TrustedPeople'); Slot = 'root' }
        )) {
            if (-not (Test-Path -LiteralPath $pair.File)) { Log "skip removal, payload missing: $($pair.File)"; continue }
            $cert = Open-PinnedCertificate $pair.File $pair.Slot
            try {
                foreach ($store in $pair.Stores) {
                    foreach ($hit in (Get-ChildItem $store | Where-Object Thumbprint -eq $cert.Thumbprint)) {
                        Remove-Item -LiteralPath $hit.PSPath -Confirm:$false
                        Log "removed $($cert.Thumbprint) from $store"
                    }
                }
            } finally { $cert.Dispose() }
        }
        exit 0
    }

    # Appx trust is machine-wide. Elevate only certificate import, then register
    # under the original user; a standard user must not install into the admin account.
    # The leaf alone in LocalMachine\TrustedPeople satisfies deployment; a signer
    # whose chain already reaches a public root (SignPath releases) needs no trust.
    $trustNeeded = $false
    if (Test-Path -LiteralPath $leafCer) {
        $leaf = Open-PinnedCertificate $leafCer 'leaf'
        try {
            $inStore = [bool](Get-ChildItem Cert:\LocalMachine\TrustedPeople -ErrorAction SilentlyContinue |
                Where-Object Thumbprint -eq $leaf.Thumbprint)
            if (-not $inStore -and -not (Test-ChainTrusted $leaf)) { $trustNeeded = $true }
        } finally { $leaf.Dispose() }
    }
    if ($trustNeeded) {
        if ($CertificateTrustPrepared) {
            throw 'Signing certificate is not trusted. Run the complete Setup.exe to prepare certificate trust before MSI installation.'
        }
        $powershell = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
        $quotedRootArg = Format-QuotedPathArg $InstallRoot
        $arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File "{0}" -InstallRoot "{1}" -TrustCertificateOnly' -f $PSCommandPath, $quotedRootArg
        if (Test-IsAdmin) {
            & $powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File $PSCommandPath -InstallRoot $quotedRootArg -TrustCertificateOnly
            if ($LASTEXITCODE -ne 0) { throw "Certificate import failed: $LASTEXITCODE" }
        } else {
            $process = Start-Process -FilePath $powershell -ArgumentList $arguments -Verb RunAs -WindowStyle Hidden -Wait -PassThru
            if ($process.ExitCode -ne 0) { throw "Certificate import failed or was cancelled: $($process.ExitCode)" }
        }
    }
    $volume = Assert-AppxExternalLocationSupported $InstallRoot
    Log "targetVolume drive=$($volume.DriveRoot) type=$($volume.DriveType) fs=$($volume.DriveFormat)"
    Ensure-ExternalLocationPermissions $InstallRoot | Out-Null

    $signature = Get-AuthenticodeSignature -LiteralPath $msix
    if ($signature.Status -ne 'Valid') { throw "MSIX signature is not trusted: $($signature.Status)" }

    foreach ($applicationFile in @(
        'WeChatBridge.Windows.exe', 'WeChatBridge.Windows.dll', 'WeChatBridge.Windows.Core.dll',
        'WeChatBridge.ShareTarget.exe', 'resources.pri',
        'Assets\Square44x44Logo.png', 'Assets\Square150x150Logo.png'
    )) {
        if (-not (Test-Path -LiteralPath (Join-Path $InstallRoot $applicationFile) -PathType Leaf)) {
            throw "Installed application file is missing: $applicationFile"
        }
    }

    Get-Process -Name 'WeChatBridge.ShareTarget', 'WeChatBridge.Windows' -ErrorAction SilentlyContinue |
        Stop-Process -Force -ErrorAction SilentlyContinue

    # Also sweep the short-lived 1.0.7 ChatBridge.* registration — same
    # publisher, so its share-menu row would linger next to 微信流's.
    $stalePackages = @(Get-AppxPackage -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -in 'WeChatBridge.Windows.ShareTarget', 'ChatBridge.Windows.ShareTarget' })
    foreach ($pkg in $stalePackages) {
        try {
            Remove-AppxPackage -Package $pkg.PackageFullName -ErrorAction Stop
            Log "removed stale package $($pkg.PackageFullName)"
        } catch {
            Log "warning: failed to remove stale package $($pkg.PackageFullName): $($_.Exception.Message)"
        }
    }
    try {
        Add-AppxPackage -Path $msix -ExternalLocation $InstallRoot -ForceApplicationShutdown
    }
    catch {
        $hresult = ('0x{0:X8}' -f ($_.Exception.HResult -band 0xffffffff))
        $errText = "$($_.Exception.Message) $($_.ErrorDetails.Message)"
        Log "Add-AppxPackage failed hr=$hresult installRoot=$InstallRoot fs=$($volume.DriveFormat) detail=$errText"
        if ($errText -match 'ActivityId\s+([0-9a-fA-F-]+)') {
            $activityId = $Matches[1]
            try {
                foreach ($entry in (Get-AppxLog -ActivityID $activityId -ErrorAction SilentlyContinue)) {
                    Log "AppxLog [$($entry.ID)] $($entry.Message)"
                }
            } catch {
                Log "Get-AppxLog failed for ${activityId}: $($_.Exception.Message)"
            }
        }
        $hint = ''
        if ($errText -match '0x800701C0' -or $hresult -eq '0x800701C0') {
            $hint = ' [诊断提示(0x800701C0): 系统中残留了旧版孤儿 AppContainer 配置文件记录，可尝试重启后以管理员清理残留或检查 StateRepository / %LOCALAPPDATA%\Packages\WeChatBridge.Windows.ShareTarget_* 后重试]'
        } elseif ($errText -match '0x80070005' -or $hresult -eq '0x80070005') {
            $hint = ' [诊断提示(0x80070005): Windows AppX 部署栈拒绝访问，请确认未以管理员身份运行安装器主用户步骤、目标盘为本地 NTFS，并检查 ClipSVC/AppXSvc 服务及 WindowsApps 目录权限]'
        }
        throw "Add-AppxPackage failed ($hresult) at '$InstallRoot' ($($volume.DriveFormat)): $($_.Exception.Message)$hint"
    }
    $registered = Get-AppxPackage -Name 'WeChatBridge.Windows.ShareTarget' -ErrorAction SilentlyContinue
    if (-not $registered) { throw 'Package registration did not stick.' }
    if ($registered.Status -ne 'Ok') { throw "Registered package is unhealthy: $($registered.Status)" }
    # A registration record alone does not grant identity to an incorrectly built
    # external EXE. Launch a side-effect-free probe as this same installing user.
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = Join-Path $InstallRoot 'WeChatBridge.ShareTarget.exe'
    $start.Arguments = '--registration-check'
    $start.WorkingDirectory = $InstallRoot
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $process = [Diagnostics.Process]::Start($start)
    try {
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(15000)) { $process.Kill(); throw 'Share identity check timed out.' }
        $output = $stdout.GetAwaiter().GetResult()
        $errors = $stderr.GetAwaiter().GetResult()
        Log "identityCheck exit=$($process.ExitCode) output=$output stderr=$errors"
        if ($process.ExitCode -ne 0) { throw 'Share component did not acquire package identity.' }
        $identity = $output | ConvertFrom-Json
        if ($identity.PackageFullName -cne $registered.PackageFullName -or
            $identity.ApplicationUserModelId -cne ($registered.PackageFamilyName + '!Share.Hub')) {
            throw 'Share component acquired an unexpected package/application identity.'
        }
    } finally { $process.Dispose() }

    # The modern Share flyout that WeChat's「其他应用」enumerates keeps a cached
    # target list. Right after a fresh Add-AppxPackage the new target is not in
    # that cache yet, so the user's FIRST forward paints an empty row (a thin
    # line) and only the SECOND open resolves to「微信流」. Broadcast
    # SHCNE_ASSOCCHANGED so the shell flushes its association / share-target
    # caches before that first forward. Runs as the installing user (same
    # session as the Share UI) and is best-effort — never fail registration.
    try {
        if (-not ('WeChatBridge.ShellNotify' -as [type])) {
            Add-Type -Namespace WeChatBridge -Name ShellNotify -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("shell32.dll")]
public static extern void SHChangeNotify(int wEventId, uint uFlags, System.IntPtr dwItem1, System.IntPtr dwItem2);
'@ -ErrorAction Stop
        }
        # SHCNE_ASSOCCHANGED = 0x08000000, SHCNF_IDLIST = 0x0000
        [WeChatBridge.ShellNotify]::SHChangeNotify(0x08000000, 0x0000, [IntPtr]::Zero, [IntPtr]::Zero)
        Log 'SHChangeNotify(SHCNE_ASSOCCHANGED) broadcast sent to refresh share-target cache'
    }
    catch {
        Log "SHChangeNotify broadcast failed (non-fatal): $($_.Exception.Message)"
    }
    Log "registered $($registered.PackageFullName) at $InstallRoot"
}
catch {
    Log "FAILED $($_.Exception.ToString()) $($_.ErrorDetails.Message)"
    throw
}
