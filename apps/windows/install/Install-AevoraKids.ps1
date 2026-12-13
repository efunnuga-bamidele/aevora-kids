#Requires -Version 5.1
<#
.SYNOPSIS
    Bootstrap for the Aevora Kids release zip: unblocks the extracted files, checks every file against the
    SHA256SUMS.txt shipped in the zip, then runs install.ps1 with the same parameters.

.DESCRIPTION
    Run it as Administrator from the folder you extracted the release zip into, with ONE line:

      powershell -ExecutionPolicy Bypass -File .\Install-AevoraKids.ps1 -ChildUser tobi -EnrolCode "1234 5678"

    Nothing is downloaded or piped into a shell: this script only works on files that are already in the folder.
    If any file is missing, changed or not listed in SHA256SUMS.txt, it stops before install.ps1 runs.

.PARAMETER ChildUser
    Windows account name of the child. Passed to install.ps1.

.PARAMETER ChildPassword
    Password for a new child account (SecureString). Passed to install.ps1 only when given.

.PARAMETER EnrolCode
    The 8-digit setup code from Aevora Parent. Passed to install.ps1 only when given.

.PARAMETER WhatIfVerifyOnly
    Only verify the files against SHA256SUMS.txt, then stop. Installs nothing and does not need Administrator.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string] $ChildUser,

    [System.Security.SecureString] $ChildPassword,

    [string] $EnrolCode,

    [switch] $WhatIfVerifyOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$root = $PSScriptRoot
$sumsName = 'SHA256SUMS.txt'
$sumsPath = Join-Path $root $sumsName

# 1. Remove the "downloaded from the internet" mark from everything that was extracted.
Get-ChildItem -LiteralPath $root -Recurse -File -Force | Unblock-File

# 2. Installing needs Administrator; only verifying does not.
if (-not $WhatIfVerifyOnly) {
    $principal = New-Object System.Security.Principal.WindowsPrincipal([System.Security.Principal.WindowsIdentity]::GetCurrent())
    if (-not $principal.IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw 'Run this from PowerShell as Administrator (Start, type PowerShell, right-click, Run as administrator).'
    }
}

# 3. Every file in the folder must be listed in SHA256SUMS.txt with the same SHA-256, and every listed file must exist.
if (-not (Test-Path -LiteralPath $sumsPath -PathType Leaf)) {
    throw "$sumsName is missing from $root. Extract the whole release zip again."
}
$expected = @{}
foreach ($line in (Get-Content -LiteralPath $sumsPath)) {
    if ([string]::IsNullOrWhiteSpace($line)) { continue }
    if ($line -notmatch '^([0-9a-fA-F]{64}) [ *](.+)$') { throw "Bad line in ${sumsName}: $line" }
    $relative = $Matches[2]
    if ($relative.StartsWith('/') -or $relative.Contains(':') -or ($relative -split '/') -contains '..') {
        throw "Unsafe path in ${sumsName}: $relative"
    }
    $expected[$relative] = $Matches[1].ToLowerInvariant()
}
if ($expected.Count -eq 0) { throw "$sumsName lists no files." }

$problems = New-Object System.Collections.Generic.List[string]
$rootLength = $root.TrimEnd('\').Length + 1
$seen = @{}
foreach ($file in (Get-ChildItem -LiteralPath $root -Recurse -File -Force)) {
    $relative = $file.FullName.Substring($rootLength).Replace('\', '/')
    if ($relative -eq $sumsName) { continue }
    $seen[$relative] = $true
    if (-not $expected.ContainsKey($relative)) { $problems.Add("not listed in ${sumsName}: $relative"); continue }
    $actual = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne $expected[$relative]) { $problems.Add("hash mismatch: $relative") }
}
foreach ($relative in $expected.Keys) {
    if (-not $seen.ContainsKey($relative)) { $problems.Add("missing: $relative") }
}
if ($problems.Count -gt 0) {
    foreach ($p in $problems) { Write-Host "  $p" }
    throw "Verification FAILED: $($problems.Count) problem(s). Do not install; download the release zip again."
}
Write-Host "Verified $($expected.Count) files against $sumsName."

if ($WhatIfVerifyOnly) { return }

# 4. Hand over to install.ps1 with the same parameters.
$installArgs = @{ ChildUser = $ChildUser }
if ($PSBoundParameters.ContainsKey('ChildPassword')) { $installArgs['ChildPassword'] = $ChildPassword }
if ($PSBoundParameters.ContainsKey('EnrolCode')) { $installArgs['EnrolCode'] = $EnrolCode }
& (Join-Path $root 'install.ps1') @installArgs
