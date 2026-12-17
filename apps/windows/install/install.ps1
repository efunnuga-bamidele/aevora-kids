#Requires -Version 5.1
<#
.SYNOPSIS
    Installs Novrin Kids for Windows: the NovrinAgent service and the Novrin tray for the child.

.DESCRIPTION
    Run as Administrator from the folder of the release zip, which holds this script, an "agent" folder
    (published Novrin.Agent) and a "tray" folder (published Novrin.Tray). Every step can be run again safely:
    running the script a second time repairs or upgrades the installation and keeps rules.json.

    What it changes is listed in docs/WINDOWS_INSTALL.md ("Technical details"). uninstall.ps1 reverses it.

.PARAMETER ChildUser
    Windows account name of the child (user name only, without the PC name). Created as a standard user if it
    does not exist. An existing account that is an administrator is refused.

.PARAMETER ChildPassword
    Password for a new child account. Needed only when the account does not exist yet; ignored otherwise.

.PARAMETER EnrolCode
    The 8-digit setup code from Novrin Parent (Devices > Add device > Windows), for example "1234 5678" (spaces are
    ignored). It is valid for 30 minutes and works once: the script sends it to Novrin and stores the laptop's keys it
    gets back in secrets.json, before it installs anything. Not needed when the laptop is already enrolled (a
    secrets.json with a device_id in a safe data folder is kept, and no code is used).

.PARAMETER SecretsFile
    For CI and testing only: a prepared secrets.json (with a device_id) that is copied instead of enrolling with a
    setup code. Parents never need it.

.PARAMETER InstallDir
    Where the programs are installed. Default: C:\Program Files\Novrin.

.EXAMPLE
    .\install.ps1 -ChildUser tobi -ChildPassword (Read-Host -AsSecureString 'Password for tobi') -EnrolCode "1234 5678"
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string] $ChildUser,

    [System.Security.SecureString] $ChildPassword,

    [string] $EnrolCode,

    [string] $SecretsFile,

    [ValidateNotNullOrEmpty()]
    [string] $InstallDir = 'C:\Program Files\Novrin'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# Novrin's Supabase project. The publishable key is a public value (it ships in every Novrin app).
$SupabaseUrl = 'https://thvgyskqesvrnzcjzviw.supabase.co'
$SupabaseKey = 'sb_publishable_niwa0yaFNcEgMUYkO0nzQA_utVQVlJ7'

$ServiceName = 'NovrinAgent'
$DataDir = Join-Path $env:ProgramData 'Novrin'
$secretsPath = Join-Path $DataDir 'secrets.json'
$rulesPath = Join-Path $DataDir 'rules.json'
$AgentExe = Join-Path $InstallDir 'Agent\Novrin.Agent.exe'
$TrayExe = Join-Path $InstallDir 'Tray\Novrin.Tray.exe'
$RunKey = 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Run'
$SafeBootKeys = @(
    "HKLM:\SYSTEM\CurrentControlSet\Control\SafeBoot\Minimal\$ServiceName",
    "HKLM:\SYSTEM\CurrentControlSet\Control\SafeBoot\Network\$ServiceName"
)

# Well-known SIDs, so the script works whatever the Windows display language.
$SidSystem = New-Object System.Security.Principal.SecurityIdentifier 'S-1-5-18'
$SidAdmins = New-Object System.Security.Principal.SecurityIdentifier 'S-1-5-32-544'
$SidUsers = New-Object System.Security.Principal.SecurityIdentifier 'S-1-5-32-545'

# Service security descriptor (SDDL), set with "sc.exe sdset".
#   D:                                   DACL (who may do what to the service):
#   (A;;CCLCSWRPWPDTLOCRRC;;;SY)         SYSTEM: query config/status, enumerate dependents, start (RP), stop (WP),
#                                        pause/continue (DT), interrogate, user-defined control, read security.
#                                        Same as the Windows default.
#   (A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA) Administrators: everything above plus change config (DC), delete (SD),
#                                        change permissions (WD) and owner (WO). Same as the Windows default, so the
#                                        parent can still stop, reconfigure and uninstall the service.
#   (A;;CCLCSWLORC;;;IU)                 Interactive users (anyone signed in at the PC, the child included):
#   (A;;CCLCSWLORC;;;SU)                 service-logon users: query config/status, enumerate dependents,
#                                        interrogate and read security only. No RP (start), no WP (SERVICE_STOP),
#                                        no DT (pause), no DC (change config), no SD (delete), and also no CR
#                                        (user-defined control codes), which the Windows default would grant.
#   There are deliberately no Deny entries: an elevated parent's token also contains the Interactive SID, and a
#   Deny would lock the parent out too. Not granting the rights is enough.
#   S:(AU;FA;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;WD)  SACL: audit failed access by Everyone. Same as the Windows default.
$ServiceSddl = 'D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCLCSWLORC;;;IU)(A;;CCLCSWLORC;;;SU)S:(AU;FA;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;WD)'

function Write-Step {
    param([string] $Message)
    Write-Host "==> $Message"
}

function Invoke-Sc {
    param([string[]] $Arguments)
    $output = & sc.exe @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "sc.exe $($Arguments -join ' ') failed with exit code ${LASTEXITCODE}: $output"
    }
}

# Owner Administrators, inheritance from the parent off, SYSTEM + Administrators full control, optionally
# Users read & execute or Users read. For a folder the entries are inherited by everything inside it.
function Set-ProtectedAcl {
    param([string] $Path, [switch] $UsersReadExecute, [switch] $UsersRead)
    $item = Get-Item -LiteralPath $Path -Force
    if ($item.PSIsContainer) {
        $acl = New-Object System.Security.AccessControl.DirectorySecurity
        $inherit = [System.Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit'
    }
    else {
        $acl = New-Object System.Security.AccessControl.FileSecurity
        $inherit = [System.Security.AccessControl.InheritanceFlags]::None
    }
    $none = [System.Security.AccessControl.PropagationFlags]::None
    $allow = [System.Security.AccessControl.AccessControlType]::Allow
    $acl.SetOwner($SidAdmins)
    $acl.SetAccessRuleProtection($true, $false)
    $full = [System.Security.AccessControl.FileSystemRights]::FullControl
    $acl.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule($SidSystem, $full, $inherit, $none, $allow)))
    $acl.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule($SidAdmins, $full, $inherit, $none, $allow)))
    if ($UsersReadExecute -or $UsersRead) {
        if ($UsersReadExecute) { $read = [System.Security.AccessControl.FileSystemRights]::ReadAndExecute }
        else { $read = [System.Security.AccessControl.FileSystemRights]::Read }
        $acl.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule($SidUsers, $read, $inherit, $none, $allow)))
    }
    $item.SetAccessControl($acl)
}

# Owner Administrators, no explicit entries, inheritance on: the item gets exactly its folder's inherited entries.
function Reset-ToInheritedAcl {
    param([System.IO.FileSystemInfo] $Item)
    if ($Item.PSIsContainer) { $acl = New-Object System.Security.AccessControl.DirectorySecurity }
    else { $acl = New-Object System.Security.AccessControl.FileSecurity }
    $acl.SetOwner($SidAdmins)
    $acl.SetAccessRuleProtection($false, $false)
    $Item.SetAccessControl($acl)
}

function Assert-NotLink {
    param([string] $Path)
    if ((Test-Path -LiteralPath $Path) -and ((Get-Item -LiteralPath $Path -Force).Attributes -band [System.IO.FileAttributes]::ReparsePoint)) {
        throw "$Path is a link (junction or symbolic link), not a real folder. Delete it and run this script again."
    }
}

# Why an existing data folder must not be kept (a child could have created it before installation, or planted a
# junction or symbolic link), or $null if it is absent or safe. Same checks as FolderSecurity in AgentHost.cs.
function Get-UntrustedReason {
    param([string] $Path)
    if (-not (Test-Path -LiteralPath $Path)) { return $null }
    $item = Get-Item -LiteralPath $Path -Force
    if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) { return 'it is a link (junction or symbolic link)' }
    if (-not $item.PSIsContainer) { return 'it is a file, not a folder' }
    try {
        $owner = $item.GetAccessControl([System.Security.AccessControl.AccessControlSections]::Owner).GetOwner([System.Security.Principal.SecurityIdentifier])
        if ($owner -ne $SidSystem -and $owner -ne $SidAdmins) { return "its owner is $owner, not Administrators or SYSTEM" }
        foreach ($child in @(Get-ChildItem -LiteralPath $Path -Force)) {
            if ($child.Attributes -band [System.IO.FileAttributes]::ReparsePoint) { return "$($child.Name) inside it is a link" }
        }
    }
    catch {
        # Typically an ACL that denies Administrators; a folder whose security cannot be read is not kept.
        return "its permissions could not be read ($($_.Exception.Message))"
    }
    return $null
}

# Takes an existing data folder that is not ours out of the way without walking or changing anything inside it. A
# child could have created it before installation and keep swapping it, or something in it, for a junction to a
# system folder: takeown, icacls (whose ACL changes propagate down the tree), Get-ChildItem and Remove-Item -Recurse
# all work by path and follow junctions. So, like the service (FolderSecurity in AgentHost.cs), this opens the item
# at that name once, as itself (a link is not followed), with backup semantics (so its ACL cannot refuse
# Administrators), and works only through that handle: a link or a file is deleted (only that name; a link's target is
# not touched); a real folder is given owner Administrators and a SYSTEM + Administrators ACL on itself only (nothing
# propagated), then renamed aside, unopened, to <name>.untrusted-<time>. Returns what was done, for the warning.
$UntrustedFolderSource = @'
using System;
using System.ComponentModel;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace NovrinInstall
{
    public static class UntrustedFolder
    {
        [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern SafeFileHandle CreateFileW(string name, uint access, uint share, IntPtr security, uint disposition, uint flags, IntPtr template);

        [StructLayout(LayoutKind.Sequential)]
        struct ByHandleFileInformation { public uint Attributes, C1, C2, A1, A2, W1, W2, Volume, SizeHigh, SizeLow, Links, IndexHigh, IndexLow; }

        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool GetFileInformationByHandle(SafeFileHandle file, out ByHandleFileInformation info);

        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool SetFileInformationByHandle(SafeFileHandle file, int infoClass, byte[] info, int size);

        [DllImport("advapi32.dll", SetLastError = true)]
        static extern bool SetKernelObjectSecurity(SafeFileHandle handle, uint securityInformation, byte[] securityDescriptor);

        [DllImport("kernel32.dll")]
        static extern IntPtr GetCurrentProcess();

        [DllImport("kernel32.dll")]
        static extern bool CloseHandle(IntPtr handle);

        [DllImport("advapi32.dll", SetLastError = true)]
        static extern bool OpenProcessToken(IntPtr process, uint access, out IntPtr token);

        [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern bool LookupPrivilegeValueW(string systemName, string name, out long luid);

        [StructLayout(LayoutKind.Sequential, Pack = 4)]
        struct TokenPrivileges { public int Count; public long Luid; public uint Attributes; }

        [DllImport("advapi32.dll", SetLastError = true)]
        static extern bool AdjustTokenPrivileges(IntPtr token, bool disableAll, ref TokenPrivileges state, int length, IntPtr previous, IntPtr returnLength);

        static void SetPrivilege(string name, bool enable)
        {
            IntPtr token;
            if (!OpenProcessToken(GetCurrentProcess(), 0x28, out token)) throw new Win32Exception(Marshal.GetLastWin32Error());
            try
            {
                long luid;
                if (!LookupPrivilegeValueW(null, name, out luid)) throw new Win32Exception(Marshal.GetLastWin32Error(), name);
                TokenPrivileges tp = new TokenPrivileges { Count = 1, Luid = luid, Attributes = enable ? 2u : 0u };
                if (!AdjustTokenPrivileges(token, false, ref tp, 0, IntPtr.Zero, IntPtr.Zero)) throw new Win32Exception(Marshal.GetLastWin32Error(), name);
                if (Marshal.GetLastWin32Error() == 1300) throw new Win32Exception(1300, name + " is not held by this account");
            }
            finally { CloseHandle(token); }
        }

        public static string MoveAside(string path)
        {
            string[] privileges = { "SeBackupPrivilege", "SeRestorePrivilege", "SeTakeOwnershipPrivilege" };
            foreach (string p in privileges) SetPrivilege(p, true);
            try
            {
                // READ_CONTROL | WRITE_DAC | WRITE_OWNER | DELETE; share all; OPEN_EXISTING; BACKUP_SEMANTICS | OPEN_REPARSE_POINT
                using (SafeFileHandle handle = CreateFileW(path, 0xF0000, 7, IntPtr.Zero, 3, 0x02200000, IntPtr.Zero))
                {
                    if (handle.IsInvalid) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not open " + path);
                    ByHandleFileInformation info;
                    if (!GetFileInformationByHandle(handle, out info)) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not read " + path);
                    FileAttributes attributes = (FileAttributes)info.Attributes;
                    bool link = (attributes & FileAttributes.ReparsePoint) != 0;
                    if (link || (attributes & FileAttributes.Directory) == 0)
                    {
                        // FileDispositionInfo: deleted when the handle closes.
                        if (!SetFileInformationByHandle(handle, 4, new byte[] { 1 }, 1)) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not delete " + path);
                        return link ? "the link was deleted (its target was not touched)" : "the file was deleted";
                    }
                    SecurityIdentifier admins = new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null);
                    DirectorySecurity security = new DirectorySecurity();
                    security.SetOwner(admins);
                    security.SetAccessRuleProtection(true, false);
                    security.AddAccessRule(new FileSystemAccessRule(new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null), FileSystemRights.FullControl, AccessControlType.Allow));
                    security.AddAccessRule(new FileSystemAccessRule(admins, FileSystemRights.FullControl, AccessControlType.Allow));
                    // OWNER | DACL, on this folder only: the kernel call does not propagate anything to what is inside.
                    if (!SetKernelObjectSecurity(handle, 5, security.GetSecurityDescriptorBinaryForm())) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not take over " + path);

                    // FileRenameInfo: BOOLEAN ReplaceIfExists (FALSE), HANDLE RootDirectory (null), DWORD FileNameLength, WCHAR FileName[].
                    string aside = path + ".untrusted-" + DateTime.UtcNow.ToString("yyyyMMdd-HHmmssfff");
                    int lengthOffset = 2 * IntPtr.Size, nameOffset = lengthOffset + 4, nameBytes = aside.Length * 2;
                    byte[] rename = new byte[nameOffset + nameBytes + IntPtr.Size];
                    BitConverter.GetBytes((uint)nameBytes).CopyTo(rename, lengthOffset);
                    Encoding.Unicode.GetBytes(aside, 0, aside.Length, rename, nameOffset);
                    if (!SetFileInformationByHandle(handle, 3, rename, rename.Length)) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not rename " + path + " to " + aside);
                    return "it was moved aside, unopened, to " + aside + " (check what is in it, then delete it)";
                }
            }
            finally { foreach (string p in privileges) SetPrivilege(p, false); }
        }
    }
}
'@

function Remove-UntrustedDataFolder {
    param([string] $Path)
    Add-Type -TypeDefinition $UntrustedFolderSource
    return [NovrinInstall.UntrustedFolder]::MoveAside($Path)
}

function Write-Utf8File {
    param([string] $Path, [string] $Text)
    [System.IO.File]::WriteAllText($Path, $Text, (New-Object System.Text.UTF8Encoding($false)))
}

# The device_id in the text of a secrets.json, or $null if the text is not JSON or has no device_id.
function Get-SecretsDeviceId {
    param([string] $Text)
    try { $parsed = $Text | ConvertFrom-Json } catch { return $null }
    if ($parsed -isnot [System.Management.Automation.PSCustomObject]) { return $null }
    $property = $parsed.PSObject.Properties['device_id']
    if ($null -eq $property -or [string]::IsNullOrWhiteSpace([string] $property.Value)) { return $null }
    return [string] $property.Value
}

# Enrols this laptop with a one-time setup code (docs/specs/DEVICE_SYNC.md, section 1) and returns the secrets.json
# text. Throws a message for the parent if the code is refused or there is no internet.
function Invoke-Enrolment {
    param([string] $Code)
    # Windows PowerShell 5.1 may still default to TLS 1.0, which Supabase refuses.
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
    $model = [string] (Get-CimInstance -ClassName Win32_ComputerSystem).Model
    $body = @{ code = $Code; platform = 'windows'; model = $model } | ConvertTo-Json
    try {
        $response = Invoke-RestMethod -Method Post -Uri "$SupabaseUrl/functions/v1/enrol-device" -Headers @{ apikey = $SupabaseKey } -ContentType 'application/json' -Body $body -TimeoutSec 60
    }
    catch {
        $status = $null
        if ($_.Exception.PSObject.Properties['Response'] -and $null -ne $_.Exception.Response) { $status = [int] $_.Exception.Response.StatusCode }
        # [char]0x2192 is the arrow: the script stays ASCII, which Windows PowerShell 5.1 reads correctly without a BOM.
        if ($status -eq 400) { throw "That setup code did not work. Check the 8 numbers and run the line again. If it still fails, the code may be used or more than 30 minutes old: in Novrin Parent, find this laptop (it says Waiting to be set up), tap Get a new code and use the new code. If it already shows Active but this laptop is not linked, tap Remove device there and use Add a device $([char]0x2192) Windows." }
        if ($status -eq 429) { throw 'Too many wrong codes were tried. Wait 10 minutes, then run the line again. If the code is more than 30 minutes old by then, tap Get a new code on this laptop in Novrin Parent (it says Waiting to be set up) and use the new code.' }
        if ($null -eq $status) { throw "Could not reach Novrin: this laptop needs internet for setup. Connect it to Wi-Fi and run the line again. The code still works for 30 minutes from when it was made. ($($_.Exception.Message))" }
        throw "Novrin had a problem linking this laptop (HTTP $status). Wait a minute and run the line again. The code still works for 30 minutes from when it was made. ($($_.ErrorDetails))"
    }
    $required = 'device_id', 'child_id', 'email', 'password', 'hotp_secret_hex', 'totp_secret_hex', 'command_key_hex', 'parent_numbers', 'time_zone'
    $missing = @($required | Where-Object { $null -eq $response -or $null -eq $response.PSObject.Properties[$_] })
    if ($missing.Count -gt 0) { throw "Novrin's answer was incomplete (missing $($missing -join ', ')). Wait a minute and run the line again. The code still works for 30 minutes from when it was made." }
    return ($response | ConvertTo-Json -Depth 5)
}

# SIDs of the direct members of a local group, read through ADSI (Get-LocalGroupMember fails on some PCs when the
# group holds an orphaned or Azure AD member).
function Get-GroupMemberSid {
    param([System.Security.Principal.SecurityIdentifier] $GroupSid)
    $groupName = $GroupSid.Translate([System.Security.Principal.NTAccount]).Value.Split('\')[-1]
    $group = [ADSI]"WinNT://$env:COMPUTERNAME/$groupName,group"
    foreach ($member in @($group.Invoke('Members'))) {
        if ($null -eq $member) { continue }
        try {
            $bytes = $member.GetType().InvokeMember('objectSid', 'GetProperty', $null, $member, $null)
            (New-Object System.Security.Principal.SecurityIdentifier($bytes, 0)).Value
        }
        catch {
            Write-Verbose "Skipped a group member whose SID could not be read: $_"
        }
    }
}

# ---------------------------------------------------------------------------------------------------------------
# 1. Checks. Nothing is changed until all of them pass.
# ---------------------------------------------------------------------------------------------------------------
$principal = New-Object System.Security.Principal.WindowsPrincipal([System.Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'This script must be run as Administrator. Right-click Windows PowerShell, choose "Run as administrator", and run it again.'
}
if (-not [Environment]::Is64BitProcess) {
    throw 'Run this script in the 64-bit "Windows PowerShell", not "Windows PowerShell (x86)".'
}

$agentSource = Join-Path $PSScriptRoot 'agent'
$traySource = Join-Path $PSScriptRoot 'tray'
foreach ($required in @((Join-Path $agentSource 'Novrin.Agent.exe'), (Join-Path $traySource 'Novrin.Tray.exe'))) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
        throw "Cannot find $required. Run this script from the unzipped release folder (it holds install.ps1, agent and tray)."
    }
}

if ($ChildUser -ieq $env:USERNAME) {
    throw "The child account '$ChildUser' is the account running this script. Run it from the parent's administrator account and name the child's account."
}

$childAccount = Get-LocalUser -Name $ChildUser -ErrorAction SilentlyContinue
if ($null -eq $childAccount -and $null -eq $ChildPassword) {
    throw "There is no Windows account called '$ChildUser'. To create it, add -ChildPassword (Read-Host -AsSecureString 'Password for $ChildUser')."
}
if ($null -ne $childAccount) {
    if ((Get-GroupMemberSid $SidAdmins) -contains $childAccount.SID.Value) {
        throw "The account '$ChildUser' is an administrator, so the controls could not hold. In Settings > Accounts > Other users, change its account type to 'Standard User', then run this script again."
    }
}

# Where the laptop's keys come from. Decided here, but the setup code is not spent until section 3: it works once, so
# every check that a parent's input or this PC can fail (sections 1 and 2: account and password policy, install folder
# writable) must pass first. A laptop that is already enrolled keeps its secrets.json (setup codes work once), but only
# from a data folder that is ours: one a child made or planted (see Get-UntrustedReason) is never read here, and
# section 4 moves it aside.
$code = $null
if ($PSBoundParameters.ContainsKey('EnrolCode')) {
    $code = $EnrolCode -replace '[\s-]', ''
    if ($code -notmatch '^[0-9]{8}$') { throw "A setup code has 8 numbers. Check it and type it again, with the quotes: -EnrolCode `"1234 5678`"." }
}
if ($null -ne $code -and $SecretsFile) { throw 'Use -EnrolCode or -SecretsFile, not both.' }
$keptDeviceId = $null
if ($null -eq (Get-UntrustedReason $DataDir) -and (Test-Path -LiteralPath $secretsPath -PathType Leaf)) {
    try { $keptDeviceId = Get-SecretsDeviceId ([System.IO.File]::ReadAllText($secretsPath)) } catch { $keptDeviceId = $null }
}
$secretsText = $null
if ($null -ne $keptDeviceId) {
    if ($null -ne $code -or $SecretsFile) { Write-Warning "This laptop is already enrolled (device $keptDeviceId); its secrets.json is kept and the setup code was not used." }
}
elseif ($SecretsFile) {
    $secretsText = [System.IO.File]::ReadAllText((Resolve-Path -LiteralPath $SecretsFile).ProviderPath)
    if ($null -eq (Get-SecretsDeviceId $secretsText)) { throw "$SecretsFile is not a secrets.json with a device_id." }
}
elseif ($null -ne $code) {
    Write-Verbose 'The setup code is used in section 3, after the account and the install folder are ready.'
}
else {
    throw 'This laptop is not linked yet. In Novrin Parent, tap Add a device, choose Windows, and add the code it shows to the line: -EnrolCode "1234 5678".'
}

# ---------------------------------------------------------------------------------------------------------------
# 2. Child account: a STANDARD user (member of Users only). Never added to Administrators. Created before the
#    setup code is used, so a password that fails the PC's password policy is refused while the code is still unspent.
# ---------------------------------------------------------------------------------------------------------------
if ($null -eq $childAccount) {
    Write-Step "Creating standard user account '$ChildUser'"
    $childAccount = New-LocalUser -Name $ChildUser -Password $ChildPassword -PasswordNeverExpires -AccountNeverExpires -Description 'Novrin Kids child account (standard user)'
}
else {
    Write-Step "Using existing standard account '$ChildUser'"
    if ($null -ne $ChildPassword) { Write-Warning "The account '$ChildUser' already exists; its password was not changed." }
}
if ((Get-GroupMemberSid $SidUsers) -notcontains $childAccount.SID.Value) {
    Add-LocalGroupMember -SID $SidUsers.Value -Member $childAccount.SID.Value
}

# The install folder must be writable too (a read-only or full disk is found now, not after the code is spent).
Assert-NotLink $InstallDir
if (-not (Test-Path -LiteralPath $InstallDir)) { New-Item -ItemType Directory -Path $InstallDir | Out-Null }
$probe = Join-Path $InstallDir ('.write-test-' + [guid]::NewGuid().ToString('N'))
try { [System.IO.File]::WriteAllText($probe, 'x') }
catch { throw "Cannot write to the install folder $InstallDir ($($_.Exception.Message)). Nothing was installed and no setup code was used." }
Remove-Item -LiteralPath $probe -Force

# ---------------------------------------------------------------------------------------------------------------
# 3. Stop what is running from a previous installation, so its files can be replaced; then enrol and, as soon as the
#    keys exist, store them (data folder + secrets.json) before anything else that can fail. If a later step throws,
#    running the script again finds this secrets.json (the kept-enrolment path) and needs no new setup code.
# ---------------------------------------------------------------------------------------------------------------
if (Get-Service -Name $ServiceName -ErrorAction SilentlyContinue) {
    Write-Step "Stopping the $ServiceName service"
    Stop-Service -Name $ServiceName -Force
    Get-Process -Name 'Novrin.Agent' -ErrorAction SilentlyContinue | Wait-Process -Timeout 30 -ErrorAction SilentlyContinue
}
Get-Process -Name 'Novrin.Tray' -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue

if ($null -ne $code -and $null -eq $keptDeviceId -and $null -eq $secretsText) {
    Write-Step 'Enrolling this laptop with the setup code'
    $secretsText = Invoke-Enrolment $code
}
$deviceId = if ($null -ne $keptDeviceId) { $keptDeviceId } else { Get-SecretsDeviceId $secretsText }

# ---------------------------------------------------------------------------------------------------------------
# 3 (continued). Data folder %ProgramData%\Novrin (same checks and ACL the service applies at every start): SYSTEM +
#    Administrators only, except rules.json, which Users may read. secrets.json is written now; rules.json later.
# ---------------------------------------------------------------------------------------------------------------
Write-Step "Preparing $DataDir"
$untrusted = Get-UntrustedReason $DataDir
if ($null -ne $untrusted) {
    $done = Remove-UntrustedDataFolder $DataDir
    Write-Warning "$DataDir was not safe ($untrusted): $done. Creating a new one."
}
if (-not (Test-Path -LiteralPath $DataDir)) { New-Item -ItemType Directory -Path $DataDir | Out-Null }
$untrusted = Get-UntrustedReason $DataDir
if ($null -ne $untrusted) { throw "$DataDir is still not safe after recreating it ($untrusted)." }
Set-ProtectedAcl -Path $DataDir
Get-ChildItem -LiteralPath $DataDir -Force | Where-Object { $_.FullName -ne $secretsPath -and $_.FullName -ne $rulesPath } | ForEach-Object { Reset-ToInheritedAcl $_ }

# secrets.json: SYSTEM + Administrators only. The ACL is set on an empty file before the secrets are written into it,
# and the file is rewritten in place (never replaced by another file), so it keeps that ACL.
Assert-NotLink $secretsPath
if ($null -ne $keptDeviceId) {
    Write-Step "Keeping secrets.json (already enrolled as device $keptDeviceId)"
}
else {
    Write-Step 'Writing secrets.json (readable by SYSTEM and Administrators only)'
    if (-not (Test-Path -LiteralPath $secretsPath)) { Write-Utf8File -Path $secretsPath -Text '' }
    Set-ProtectedAcl -Path $secretsPath
    Write-Utf8File -Path $secretsPath -Text ($secretsText.Trim() + "`r`n")
}
Set-ProtectedAcl -Path $secretsPath

# ---------------------------------------------------------------------------------------------------------------
# 4. Programs: InstallDir\Agent and InstallDir\Tray. Administrators + SYSTEM full control, Users read & execute.
# ---------------------------------------------------------------------------------------------------------------
Write-Step "Copying the programs to $InstallDir"
Set-ProtectedAcl -Path $InstallDir -UsersReadExecute
foreach ($pair in @(@($agentSource, 'Agent'), @($traySource, 'Tray'))) {
    $target = Join-Path $InstallDir $pair[1]
    Assert-NotLink $target
    if (-not (Test-Path -LiteralPath $target)) { New-Item -ItemType Directory -Path $target | Out-Null }
    Copy-Item -Path (Join-Path $pair[0] '*') -Destination $target -Recurse -Force
}
Get-ChildItem -LiteralPath $InstallDir -Recurse -Force | ForEach-Object { Reset-ToInheritedAcl $_ }
# Drop the "downloaded from the internet" mark that unzipping copies onto every file.
Get-ChildItem -LiteralPath $InstallDir -Recurse -File | Unblock-File

# ---------------------------------------------------------------------------------------------------------------
# 5. rules.json (the data folder and secrets.json are already in place, see section 3).
# ---------------------------------------------------------------------------------------------------------------
# rules.json: format in docs/WINDOWS_RULES_FORMAT.md.
Assert-NotLink $rulesPath
$childJson = ConvertTo-Json -InputObject $ChildUser
if (-not (Test-Path -LiteralPath $rulesPath)) {
    Write-Step "Writing default rules.json for '$ChildUser'"
    $defaultRules = @"
{
  "version": 1,
  "child_accounts": [$childJson],
  "apps": { "always": [], "study": [], "fun": [], "blocked": [] },
  "schedule": [],
  "blocked_domains": [],
  "fun": { "daily_cap_school_day": 120, "daily_cap_weekend": 180, "rollover_cap": 60 },
  "offline_unlock_minutes": 30,
  "time_zone": "Africa/Lagos"
}
"@
    Write-Utf8File -Path $rulesPath -Text ($defaultRules + "`r`n")
}
else {
    try {
        $rules = [System.IO.File]::ReadAllText($rulesPath) | ConvertFrom-Json
    }
    catch {
        $rules = $null
    }
    if ($null -eq $rules -or $rules -isnot [System.Management.Automation.PSCustomObject]) {
        Write-Warning "rules.json exists but could not be read here (comments or trailing commas are not understood by this script). It was left unchanged: check that `"child_accounts`" contains $childJson."
    }
    else {
        $accounts = @()
        if ($rules.PSObject.Properties['child_accounts'] -and $null -ne $rules.child_accounts) { $accounts = @($rules.child_accounts) }
        if ($accounts -contains $ChildUser) {
            Write-Step "rules.json already lists '$ChildUser'; left unchanged"
        }
        else {
            Write-Step "Adding '$ChildUser' to child_accounts in rules.json"
            $updated = [string[]]($accounts + $ChildUser)
            if ($rules.PSObject.Properties['child_accounts']) { $rules.child_accounts = $updated }
            else { $rules | Add-Member -NotePropertyName 'child_accounts' -NotePropertyValue $updated }
            Write-Utf8File -Path $rulesPath -Text (($rules | ConvertTo-Json -Depth 20) + "`r`n")
        }
    }
}
# rules.json: its own protected ACL, SYSTEM + Administrators full control, Users read only.
Set-ProtectedAcl -Path $rulesPath -UsersRead

# ---------------------------------------------------------------------------------------------------------------
# 6. Service NovrinAgent: LocalSystem, automatic start (not delayed), restarted on failure, not stoppable by
#    standard users.
# ---------------------------------------------------------------------------------------------------------------
$imagePath = '"' + $AgentExe + '"'
$existing = Get-CimInstance -ClassName Win32_Service -Filter "Name='$ServiceName'"
if ($null -eq $existing) {
    Write-Step "Creating the $ServiceName service"
    New-Service -Name $ServiceName -BinaryPathName $imagePath -DisplayName 'Novrin Kids Agent' -Description 'Novrin Kids parental controls: schedule, fun-time limits and blocked apps and sites.' -StartupType Automatic | Out-Null
}
else {
    Write-Step "Updating the $ServiceName service"
    if ($existing.PathName -ne $imagePath) {
        $result = Invoke-CimMethod -InputObject $existing -MethodName Change -Arguments @{ PathName = $imagePath }
        if ($result.ReturnValue -ne 0) { throw "Could not change the $ServiceName program path (Win32_Service.Change returned $($result.ReturnValue))." }
    }
}
# "start= auto" also turns delayed automatic start off; "obj= LocalSystem" runs it as SYSTEM.
Invoke-Sc @('config', $ServiceName, 'start=', 'auto', 'obj=', 'LocalSystem')
# Restart 5 s after each failure; the failure count resets after a day without failures.
Invoke-Sc @('failure', $ServiceName, 'reset=', '86400', 'actions=', 'restart/5000/restart/5000/restart/5000')
# Also apply the restart actions when the service stops itself with an error exit code, not only on a crash.
Invoke-Sc @('failureflag', $ServiceName, '1')
# Permissions on the service itself: see $ServiceSddl at the top of this script.
Invoke-Sc @('sdset', $ServiceName, $ServiceSddl)

# ---------------------------------------------------------------------------------------------------------------
# 7. Safe Mode: let the service start in Safe Mode and Safe Mode with Networking.
# ---------------------------------------------------------------------------------------------------------------
Write-Step 'Registering the service for Safe Mode'
foreach ($key in $SafeBootKeys) {
    if (-not (Test-Path -LiteralPath $key)) { New-Item -Path $key | Out-Null }
    Set-Item -LiteralPath $key -Value 'Service'
}

# ---------------------------------------------------------------------------------------------------------------
# 8. Tray: starts at every sign-in (all accounts).
# ---------------------------------------------------------------------------------------------------------------
Write-Step 'Starting the tray at sign-in'
Set-ItemProperty -LiteralPath $RunKey -Name 'NovrinTray' -Value ('"' + $TrayExe + '"') -Type String

# ---------------------------------------------------------------------------------------------------------------
# 9. Start and report.
# ---------------------------------------------------------------------------------------------------------------
Write-Step "Starting the $ServiceName service"
# Start-Service would wait forever if the service hung while starting; wait at most 60 seconds instead.
$starting = Get-Service -Name $ServiceName
$starting.Start()
try { $starting.WaitForStatus('Running', [TimeSpan]::FromSeconds(60)) }
catch { throw "The $ServiceName service did not start within 60 seconds (status: $((Get-Service -Name $ServiceName).Status)). See Event Viewer, Windows Logs, Application." }
$service = Get-Service -Name $ServiceName

Write-Host ''
Write-Host 'Novrin Kids is installed.'
Write-Host "  Child account : $ChildUser (standard user)"
Write-Host "  Programs      : $InstallDir"
Write-Host "  Rules         : $rulesPath"
Write-Host "  Enrolled as   : device $deviceId"
Write-Host "  Secrets       : $secretsPath (SYSTEM and Administrators only)"
Write-Host "  Service       : $ServiceName is $($service.Status), starts automatically, restarts after a failure, also in Safe Mode"
Write-Host "  Tray          : starts when $ChildUser signs in (sign out and back in if $ChildUser is signed in now)"
Write-Host ''
Write-Host "Next: edit $rulesPath as this administrator account to choose fun and blocked apps and the schedule (docs/WINDOWS_RULES_FORMAT.md)."
