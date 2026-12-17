#Requires -Version 5.1
<#
.SYNOPSIS
    Removes Novrin Kids for Windows: reverses every change install.ps1 makes.

.DESCRIPTION
    Run as Administrator. Stops and deletes the NovrinAgent service, removes its Safe Mode registration, the tray's
    sign-in entry, the blocked-sites block the service wrote into the hosts file, the program folder and
    %ProgramData%\Novrin (rules, fun-time balance, secret). Every step can be run again safely.

    The child's Windows account is kept, because deleting it would also delete the child's files. To delete it
    yourself: Remove-LocalUser -Name <name>.

.PARAMETER InstallDir
    The folder the programs were installed to. Default: C:\Program Files\Novrin.
#>
[CmdletBinding()]
param(
    [ValidateNotNullOrEmpty()]
    [string] $InstallDir = 'C:\Program Files\Novrin'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$ServiceName = 'NovrinAgent'
$DataDir = Join-Path $env:ProgramData 'Novrin'
$RunKey = 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Run'
$SafeBootKeys = @(
    "HKLM:\SYSTEM\CurrentControlSet\Control\SafeBoot\Minimal\$ServiceName",
    "HKLM:\SYSTEM\CurrentControlSet\Control\SafeBoot\Network\$ServiceName"
)
# Must match HostsFile.Begin / HostsFile.End in apps/windows/src/Novrin.Agent.Core/HostsFile.cs.
$HostsBegin = '# BEGIN Novrin (managed by the Novrin service; edits are overwritten)'
$HostsEnd = '# END Novrin'

function Write-Step {
    param([string] $Message)
    Write-Host "==> $Message"
}

# Retries for a few seconds: the service's files can stay locked briefly after it stops.
function Remove-FolderWithRetry {
    param([string] $Path)
    for ($attempt = 1; Test-Path -LiteralPath $Path; $attempt++) {
        try {
            Remove-Item -LiteralPath $Path -Recurse -Force
        }
        catch {
            if ($attempt -ge 10) { throw }
            Start-Sleep -Seconds 1
        }
    }
}

$principal = New-Object System.Security.Principal.WindowsPrincipal([System.Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'This script must be run as Administrator. Right-click Windows PowerShell, choose "Run as administrator", and run it again.'
}
if (-not [Environment]::Is64BitProcess) {
    throw 'Run this script in the 64-bit "Windows PowerShell", not "Windows PowerShell (x86)".'
}

Write-Step 'Closing the tray'
Get-Process -Name 'Novrin.Tray' -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue

if (Get-Service -Name $ServiceName -ErrorAction SilentlyContinue) {
    Write-Step "Stopping and deleting the $ServiceName service"
    Stop-Service -Name $ServiceName -Force
    Get-Process -Name 'Novrin.Agent' -ErrorAction SilentlyContinue | Wait-Process -Timeout 30 -ErrorAction SilentlyContinue
    & sc.exe delete $ServiceName | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "sc.exe delete $ServiceName failed with exit code $LASTEXITCODE." }
}

# Left by an update that was never committed (the agent's Updater.CreateRollBackTask): \Novrin\AgentRollBack, and
# NovrinAgentRollBack in the root folder from earlier builds. Then the \Novrin task folder, if empty.
foreach ($task in @(Get-ScheduledTask -TaskPath '\Novrin\' -TaskName 'AgentRollBack' -ErrorAction SilentlyContinue) +
                  @(Get-ScheduledTask -TaskPath '\' -TaskName 'NovrinAgentRollBack' -ErrorAction SilentlyContinue)) {
    Write-Step "Removing the $($task.TaskPath)$($task.TaskName) scheduled task"
    Unregister-ScheduledTask -InputObject $task -Confirm:$false
}
try {
    $scheduler = New-Object -ComObject 'Schedule.Service'
    $scheduler.Connect()
    $scheduler.GetFolder('\').DeleteFolder('Novrin', 0)
}
catch { Write-Verbose "No empty \Novrin task folder to remove: $_" }

Write-Step 'Removing the Safe Mode registration'
foreach ($key in $SafeBootKeys) {
    if (Test-Path -LiteralPath $key) { Remove-Item -LiteralPath $key -Recurse -Force }
}

Write-Step 'Removing the tray from sign-in'
if (Get-ItemProperty -LiteralPath $RunKey -Name 'NovrinTray' -ErrorAction SilentlyContinue) {
    Remove-ItemProperty -LiteralPath $RunKey -Name 'NovrinTray'
}

Write-Step 'Removing blocked sites from the hosts file'
$hostsPath = Join-Path ([Environment]::GetFolderPath('System')) 'drivers\etc\hosts'
if (Test-Path -LiteralPath $hostsPath) {
    # Same rule as HostsFile.Apply: the block is removed only when both markers are found.
    $lines = [System.IO.File]::ReadAllLines($hostsPath)
    $begin = -1
    $end = -1
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($begin -lt 0) { if ($lines[$i].Trim() -eq $HostsBegin) { $begin = $i } }
        elseif ($lines[$i].Trim() -eq $HostsEnd) { $end = $i; break }
    }
    if ($begin -ge 0 -and $end -ge 0) {
        $kept = @(for ($i = 0; $i -lt $lines.Count; $i++) { if ($i -lt $begin -or $i -gt $end) { $lines[$i] } })
        [System.IO.File]::WriteAllText($hostsPath, (($kept -join "`r`n") + "`r`n"), (New-Object System.Text.UTF8Encoding($false)))
    }
}

Write-Step "Deleting $InstallDir"
Remove-FolderWithRetry $InstallDir

Write-Step "Deleting $DataDir (rules, fun-time balance, secret)"
Remove-FolderWithRetry $DataDir

Write-Host ''
Write-Host 'Novrin Kids has been removed. The child accounts were kept; delete one with Remove-LocalUser -Name <name> if you no longer need it.'
