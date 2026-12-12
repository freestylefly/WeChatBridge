[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$InstallRoot,
    [string]$CertificateThumbprint
)

$ErrorActionPreference = 'Stop'
$installRoot = [IO.Path]::GetFullPath($InstallRoot.Trim().Trim('"'))
$trimmedRoot = $installRoot.TrimEnd('\', '/')
if ($trimmedRoot -match '^[A-Za-z]:$') {
    $installRoot = $trimmedRoot + '\'
} else {
    $installRoot = $trimmedRoot
}
if ($installRoot -match '^\\\\') {
    throw "InstallRoot '$installRoot' is a UNC/network path. MSIX sparse-package registration requires a local NTFS drive."
}
$driveRoot = [IO.Path]::GetPathRoot($installRoot)
$driveInfo = [IO.DriveInfo]::new($driveRoot)
if ($driveInfo.DriveType -eq [IO.DriveType]::Network -or
    -not [string]::Equals($driveInfo.DriveFormat, 'NTFS', [StringComparison]::OrdinalIgnoreCase)) {
    throw "InstallRoot '$installRoot' requires a local NTFS volume (found DriveType=$($driveInfo.DriveType), DriveFormat=$($driveInfo.DriveFormat))."
}
$installRoot = (New-Item -ItemType Directory -Force -Path $installRoot | Select-Object -ExpandProperty FullName).TrimEnd('\')
if ($installRoot -match '^[A-Za-z]:$') { $installRoot += '\' }
$registrationLog = Join-Path $installRoot 'registration.log'
function Write-RegistrationLog([string]$message) {
    Add-Content -Path $registrationLog -Value ("{0:O} {1}" -f [DateTimeOffset]::UtcNow, $message)
}
trap {
    $hresult = ('0x{0:X8}' -f ($_.Exception.HResult -band 0xffffffff))
    Write-RegistrationLog "失败 $hresult $($_.Exception.Message)"
    throw
}

$helper = Join-Path $installRoot 'WeChatBridge.ShareTarget.exe'
if (-not (Test-Path $helper)) {
    # Development trees published before the single-directory layout kept the
    # helper under share-target\.
    $helper = Join-Path $installRoot 'share-target\WeChatBridge.ShareTarget.exe'
}
$manifestDir = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\packaging\SparsePackage'))
$manifestPath = Join-Path $manifestDir 'AppxManifest.xml'
$packagePath = Join-Path $installRoot 'WeChatBridge.ShareTarget.msix'

if (-not (Test-Path $helper)) { throw "Share Target helper not found: $helper" }
if (-not (Test-Path (Join-Path $installRoot 'WeChatBridge.Windows.exe'))) { throw 'WPF host not found under InstallRoot.' }
if (-not (Test-Path $manifestPath)) { throw "Sparse package manifest not found: $manifestPath" }

# An AllowExternalContent package resolves the paths its manifest declares against the
# external location, not against the payload copy under WindowsApps. The logos therefore
# have to exist under the install root as well, or the shell cannot resolve the share
# target and silently leaves it out of the share sheet.
$assetSource = Join-Path $manifestDir 'Assets'
if (Test-Path $assetSource) {
    $assetTarget = Join-Path $installRoot 'Assets'
    New-Item -ItemType Directory -Force -Path $assetTarget | Out-Null
    Get-ChildItem -Path $assetSource -Force | ForEach-Object {
        Copy-Item -Path $_.FullName -Destination (Join-Path $assetTarget $_.Name) -Recurse -Force
    }
    Write-RegistrationLog "已同步图标资源到外部内容目录：$assetTarget"
}

if (-not $CertificateThumbprint) {
    $CertificateThumbprint = (Get-ChildItem Cert:\CurrentUser\My |
        Where-Object Subject -eq 'CN=WeChatBridge Windows Dev' |
        Sort-Object NotAfter -Descending | Select-Object -First 1).Thumbprint
}
if (-not $CertificateThumbprint) { throw 'Run new-dev-certificate.ps1 first.' }
$certificate = Get-ChildItem Cert:\CurrentUser\My\$CertificateThumbprint -ErrorAction SilentlyContinue
if (-not $certificate) { throw "Development certificate not found: $CertificateThumbprint" }

$packScript = Join-Path $PSScriptRoot 'pack-msix.ps1'
& $packScript -Publisher 'CN=WeChatBridge Windows Dev' -OutputPath $packagePath -ExternalContentDirectory $installRoot
$signTool = Get-Command signtool.exe -ErrorAction SilentlyContinue
if (-not $signTool) {
    $signTool = Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\bin\*\x64\signtool.exe" -ErrorAction SilentlyContinue |
        Sort-Object FullName -Descending | Select-Object -First 1
}
if (-not $signTool) { throw 'signtool.exe was not found. Install the Windows SDK or add it to PATH.' }
$signToolPath = if ($signTool.FullName) { $signTool.FullName } else { $signTool.Source }
& $signToolPath sign /fd SHA256 /sha1 $CertificateThumbprint /tr http://timestamp.digicert.com /td sha256 $packagePath
if ($LASTEXITCODE -ne 0) { throw "SignTool failed with exit code $LASTEXITCODE." }

$signature = Get-AuthenticodeSignature -LiteralPath $packagePath
if ($signature.Status -ne 'Valid') {
    throw "The MSIX signature is not trusted ($($signature.Status): $($signature.StatusMessage)). Import the leaf .cer into Cert:\LocalMachine\TrustedPeople (elevated) and retry."
}

# Best-effort ACL check for non-C drives so AppContainer shell hosts can read external assets.
if (-not [string]::Equals([IO.Path]::GetPathRoot($installRoot).TrimEnd('\'), $installRoot.TrimEnd('\'), [StringComparison]::OrdinalIgnoreCase)) {
    try {
        $sid = [Security.Principal.SecurityIdentifier]::new('S-1-15-2-1')
        $acl = [IO.Directory]::GetAccessControl($installRoot)
        $rights = [Security.AccessControl.FileSystemRights]::ReadAndExecute
        $inherit = [Security.AccessControl.InheritanceFlags]::ContainerInherit -bor [Security.AccessControl.InheritanceFlags]::ObjectInherit
        $rule = [Security.AccessControl.FileSystemAccessRule]::new($sid, $rights, $inherit, [Security.AccessControl.PropagationFlags]::None, [Security.AccessControl.AccessControlType]::Allow)
        $acl.AddAccessRule($rule)
        [IO.Directory]::SetAccessControl($installRoot, $acl)
    } catch {
        Write-RegistrationLog "提示：设置 ALL APPLICATION PACKAGES 权限失败（已跳过）：$($_.Exception.Message)"
    }
}

Get-AppxPackage -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -in 'WeChatBridge.Windows.ShareTarget', 'ChatBridge.Windows.ShareTarget' } |
    Remove-AppxPackage -ErrorAction SilentlyContinue
try {
    Add-AppxPackage -Path $packagePath -ExternalLocation $installRoot
}
catch {
    $hresult = ('0x{0:X8}' -f ($_.Exception.HResult -band 0xffffffff))
    $errText = "$($_.Exception.Message) $($_.ErrorDetails.Message)"
    if ($errText -match 'ActivityId\s+([0-9a-fA-F-]+)') {
        $activityId = $Matches[1]
        foreach ($entry in (Get-AppxLog -ActivityID $activityId -ErrorAction SilentlyContinue)) {
            Write-RegistrationLog "AppxLog [$($entry.ID)] $($entry.Message)"
        }
    }
    throw "Add-AppxPackage failed ($hresult) at '$installRoot': $($_.Exception.Message)"
}
$registered = Get-AppxPackage -Name 'WeChatBridge.Windows.ShareTarget' -ErrorAction SilentlyContinue
if (-not $registered) { throw 'Add-AppxPackage returned but the package is not registered.' }
Write-RegistrationLog "成功 $($registered.PackageFullName)"
Write-Output "Registered: $($registered.PackageFullName)"
