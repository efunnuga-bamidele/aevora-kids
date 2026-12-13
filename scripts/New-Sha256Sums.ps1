#Requires -Version 5.1
<#
.SYNOPSIS
    Writes a SHA256SUMS.txt ("<hash>  <relative/path>", ASCII, LF) for a folder or for named files in it.
.PARAMETER Root
    Folder the paths are relative to.
.PARAMETER Files
    File names (relative to Root) to list. When omitted, every file under Root except the output file.
.PARAMETER Out
    Output file name inside Root. Default SHA256SUMS.txt.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $Root,
    [string[]] $Files,
    [string] $Out = 'SHA256SUMS.txt'
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$rootPath = (Resolve-Path -LiteralPath $Root).ProviderPath.TrimEnd('\')
if ($Files) {
    $relatives = @($Files | ForEach-Object { $_.Replace('\', '/') })
} else {
    $relatives = @(Get-ChildItem -LiteralPath $rootPath -Recurse -File -Force |
        ForEach-Object { $_.FullName.Substring($rootPath.Length + 1).Replace('\', '/') } |
        Where-Object { $_ -ne $Out })
}
if ($relatives.Count -eq 0) { throw 'No files to hash.' }
$sb = New-Object System.Text.StringBuilder
foreach ($relative in ($relatives | Sort-Object { $_ } -CaseSensitive)) {
    $hash = (Get-FileHash -LiteralPath (Join-Path $rootPath $relative) -Algorithm SHA256).Hash.ToLowerInvariant()
    [void] $sb.Append("$hash  $relative`n")
}
[System.IO.File]::WriteAllText((Join-Path $rootPath $Out), $sb.ToString(), [System.Text.Encoding]::ASCII)
Write-Host "Wrote $Out ($($relatives.Count) files)"
