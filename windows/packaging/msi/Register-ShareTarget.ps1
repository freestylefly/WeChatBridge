[CmdletBinding()]
param([string]$InstallRoot, [switch]$TrustCertificateOnly, [switch]$CertificateTrustPrepared, [switch]$RemoveCertificateOnly)

$ErrorActionPreference = 'Stop'
if (-not $InstallRoot) {
    $InstallRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
}
$InstallRoot = [IO.Path]::GetFullPath($InstallRoot)
$logDirectory = Join-Path $env:LOCALAPPDATA 'WeChatBridge\Logs\Install'
New-Item -ItemType Directory -Path $logDirectory -Force | Out-Null
$log = Join-Path $logDirectory ("register-sharetarget-{0}-{1}.log" -f (Get-Date -Format 'yyyyMMdd-HHmmss'), $PID)

function Log([string]$m) {
    Add-Content -Path $log -Value ("{0:O} {1}" -f [DateTimeOffset]::UtcNow, $m)
}

try {
    Log "user=$([Security.Principal.WindowsIdentity]::GetCurrent().User.Value) installRoot=$InstallRoot trustOnly=$TrustCertificateOnly"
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
        $arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File "{0}" -InstallRoot "{1}" -TrustCertificateOnly' -f $PSCommandPath, $InstallRoot
        if (Test-IsAdmin) {
            & $powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File $PSCommandPath -InstallRoot $InstallRoot -TrustCertificateOnly
            if ($LASTEXITCODE -ne 0) { throw "Certificate import failed: $LASTEXITCODE" }
        } else {
            $process = Start-Process -FilePath $powershell -ArgumentList $arguments -Verb RunAs -WindowStyle Hidden -Wait -PassThru
            if ($process.ExitCode -ne 0) { throw "Certificate import failed or was cancelled: $($process.ExitCode)" }
        }
    }
    $signature = Get-AuthenticodeSignature -FilePath $msix
    if ($signature.Status -ne 'Valid') { throw "MSIX signature is not trusted: $($signature.Status)" }

    foreach ($applicationFile in @(
        'WeChatBridge.Windows.exe', 'WeChatBridge.Windows.dll', 'WeChatBridge.Windows.Core.dll',
        'WeChatBridge.ShareTarget.exe', 'WeChatBridge.ShareTarget.dll', 'resources.pri',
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
    Get-AppxPackage -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -in 'WeChatBridge.Windows.ShareTarget', 'ChatBridge.Windows.ShareTarget' } |
        Remove-AppxPackage -ErrorAction SilentlyContinue
    Add-AppxPackage -Path $msix -ExternalLocation $InstallRoot
    $registered = Get-AppxPackage -Name 'WeChatBridge.Windows.ShareTarget' -ErrorAction SilentlyContinue
    if (-not $registered) { throw 'Package registration did not stick.' }
    if ($registered.Status -ne 'Ok') { throw "Registered package is unhealthy: $($registered.Status)" }
    # A registration record alone does not grant identity to an incorrectly built
    # external EXE. Launch a side-effect-free probe as this same installing user.
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = Join-Path $InstallRoot 'WeChatBridge.ShareTarget.exe'
    $start.Arguments = '--registration-check'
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
    Log "registered $($registered.PackageFullName) at $InstallRoot"
}
catch {
    Log "FAILED $($_.Exception.ToString()) $($_.ErrorDetails.Message)"
    throw
}
