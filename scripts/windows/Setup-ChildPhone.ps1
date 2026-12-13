#Requires -Version 5.1
<#
.SYNOPSIS
    Makes Novrin Kids the Device Owner of a child's Android phone that is already in use, over USB, without a
    factory reset. Meant to be run by a parent who controls the child's Windows laptop remotely (for example with
    RustDesk) while the phone is plugged into that laptop.

.DESCRIPTION
    Run it in a normal (not Administrator) Windows PowerShell window:

      powershell -NoProfile -ExecutionPolicy Bypass -File .\Setup-ChildPhone.ps1

    What it does, printing one plain-English line per step:
      1. Downloads scrcpy (shows and controls the phone on the laptop screen; it includes adb) and checks it against
         a SHA-256 pinned in this script.
      2. Downloads the Novrin Kids app from the project's GitHub release and checks it against the release's
         SHA256SUMS-android.txt.
      3. Waits for exactly one phone with USB debugging allowed.
      4. Opens the phone's screen in a window on the laptop.
      5. Checks whether the phone already has a Device Owner.
      6. Installs Novrin Kids.
      7. Lists the accounts and extra users that must be removed, and re-checks until there are none.
      8. Makes Novrin Kids the Device Owner (adb shell dpm set-device-owner).
      9. Opens Novrin Kids and prints the steps that are left (the setup code from Novrin Parent).

    Files are kept in %LOCALAPPDATA%\Novrin\phone-setup, so running it again reuses what was already downloaded
    and checked. See docs/REMOTE_PHONE_SETUP.md.

.PARAMETER ReleaseTag
    Novrin Kids release to install, for example v0.2.0. Default: the latest release.

.PARAMETER SelfTest
    Only test the parsing and decision functions against built-in sample outputs, then exit (0 = all passed).
    Downloads nothing and needs no phone.
#>
[CmdletBinding()]
param(
    [string] $ReleaseTag,

    [switch] $SelfTest
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# scrcpy release used for the phone window and adb. The hash is the one Genymobile publishes in the release's
# SHA256SUMS.txt, cross-checked by downloading the zip and hashing it.
$ScrcpyVersion = 'v5.1'
$ScrcpyZipName = "scrcpy-win64-$ScrcpyVersion.zip"
$ScrcpyZipUrl = "https://github.com/Genymobile/scrcpy/releases/download/$ScrcpyVersion/$ScrcpyZipName"
$ScrcpySha256 = 'c605b06a5875f54dcceecc499dcee0eca0e3102ecfacf738660c12dbcbdc78d4'

$Repo = 'efunnuga-bamidele/novrin-kids'
$Package = 'org.novrin.kids'
$AdminComponent = 'org.novrin.kids/.admin.NovrinAdminReceiver'
$LaunchActivity = 'org.novrin.kids/.ui.MainActivity'

# ---------------------------------------------------------------------------------------------------------------
# Parsing and decisions. These only look at text, so -SelfTest can check them without a phone.
# ---------------------------------------------------------------------------------------------------------------

function Split-Lines([string] $Text) {
    if ([string]::IsNullOrEmpty($Text)) { return }
    $Text -split "\r?\n"
}

# `adb devices` -> one object per listed device: Serial, State.
function Get-AdbDevices([string] $Text) {
    foreach ($line in (Split-Lines $Text)) {
        $trimmed = $line.Trim()
        if ($trimmed -eq '' -or $trimmed.StartsWith('*') -or $trimmed -like 'List of devices*') { continue }
        if ($trimmed -match '^(\S+)\s+(.+)$') {
            [pscustomobject]@{ Serial = $Matches[1]; State = $Matches[2].Trim() }
        }
    }
}

# What to do about the devices adb lists. Status: Ready, None, Unauthorized, NotReady (wait) or Multiple (stop).
function Get-DeviceDecision([object[]] $Devices) {
    $list = @($Devices | Where-Object { $null -ne $_ })
    if ($list.Count -eq 0) {
        return [pscustomobject]@{ Status = 'None'; Serial = $null
            Message = 'No phone found yet. Check the phone is plugged in with a data cable (not a charge-only cable) and that USB debugging is on in Developer options.' }
    }
    if ($list.Count -gt 1) {
        return [pscustomobject]@{ Status = 'Multiple'; Serial = $null
            Message = ('{0} phones or tablets are connected ({1}). Unplug all but the child''s phone, then run this again.' -f $list.Count, (($list | ForEach-Object { $_.Serial }) -join ', ')) }
    }
    $d = $list[0]
    switch -Regex ($d.State) {
        '^device$' {
            return [pscustomobject]@{ Status = 'Ready'; Serial = $d.Serial; Message = 'Phone connected and USB debugging allowed.' }
        }
        '^(unauthorized|authorizing)$' {
            return [pscustomobject]@{ Status = 'Unauthorized'; Serial = $d.Serial
                Message = 'The phone is connected but has not allowed this laptop yet. On the phone: tick "Always allow from this computer" and tap Allow. No prompt? Unplug the cable and plug it in again.' }
        }
        default {
            return [pscustomobject]@{ Status = 'NotReady'; Serial = $d.Serial
                Message = ('The phone is connected but not ready (adb says "{0}"). Unplug the cable and plug it in again; unlock the phone.' -f $d.State) }
        }
    }
}

# `adb shell dumpsys account` -> one object per signed-in account: Name, Type (duplicates removed).
function Get-PhoneAccounts([string] $Text) {
    $seen = @{}
    foreach ($line in (Split-Lines $Text)) {
        if ($line -match 'Account \{name=(.*), type=([^,}]+)\}') {
            $key = $Matches[1] + '|' + $Matches[2]
            if ($seen.ContainsKey($key)) { continue }
            $seen[$key] = $true
            [pscustomobject]@{ Name = $Matches[1]; Type = $Matches[2].Trim() }
        }
    }
}

# A dumpsys account output we can trust always has at least one "Accounts: <n>" line.
function Test-AccountDump([string] $Text) {
    return [bool]($Text -match '(?m)^\s*Accounts:\s*\d+')
}

function Get-AccountFriendlyName([string] $Type) {
    $names = @{
        'com.google'                    = 'Google account'
        'com.xiaomi'                    = 'Mi account (Xiaomi)'
        'com.whatsapp'                  = 'WhatsApp'
        'com.whatsapp.w4b'              = 'WhatsApp Business'
        'org.telegram.messenger'        = 'Telegram'
        'com.facebook.auth.login'       = 'Facebook'
        'com.facebook.messenger'        = 'Messenger'
        'com.google.android.gm.exchange' = 'Work email (Exchange)'
    }
    if ($names.ContainsKey($Type)) { return $names[$Type] }
    return "an app's account ($Type)"
}

# `adb shell pm list users` -> one object per user: Id, Name.
function Get-PhoneUsers([string] $Text) {
    foreach ($line in (Split-Lines $Text)) {
        if ($line -match 'UserInfo\{(\d+):(.*):([0-9a-fA-F]+)\}') {
            [pscustomobject]@{ Id = [int]$Matches[1]; Name = $Matches[2] }
        }
    }
}

# Everything that stops `dpm set-device-owner`, as lines to show the parent. Empty means ready.
function Get-SetupBlockers([string] $AccountsText, [string] $UsersText) {
    if (-not (Test-AccountDump $AccountsText)) {
        'Could not read the phone''s accounts. Is it still plugged in and unlocked?'
    }
    else {
        foreach ($a in @(Get-PhoneAccounts $AccountsText)) {
            'Account to remove: {0} - {1}' -f (Get-AccountFriendlyName $a.Type), $a.Name
        }
    }
    $users = @(Get-PhoneUsers $UsersText)
    if ($users.Count -eq 0) {
        'Could not read the phone''s users. Is it still plugged in and unlocked?'
    }
    foreach ($u in $users) {
        if ($u.Id -eq 0) { continue }
        $what = 'an extra user'
        if ($u.Id -eq 999 -or $u.Name -match 'XSpace|Dual|Twin|Clone') { $what = 'Dual apps / App twin' }
        elseif ($u.Name -match 'Second space') { $what = 'Second space' }
        elseif ($u.Name -match 'Guest') { $what = 'Guest user' }
        elseif ($u.Name -match 'Work') { $what = 'Work profile' }
        'User to remove: {0} ("{1}", user {2})' -f $what, $u.Name, $u.Id
    }
}

# `adb shell dumpsys device_policy` -> package of the Device Owner, or $null when there is none.
function Get-DeviceOwnerPackage([string] $Text) {
    $lines = @(Split-Lines $Text)
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if (-not ($lines[$i] -match '^(\s*)Device Owner:\s*$')) { continue }
        $indent = $Matches[1].Length
        $admin = $null
        for ($j = $i + 1; $j -lt $lines.Count; $j++) {
            $line = $lines[$j]
            if ($line.Trim() -eq '') { break }
            if (($line.Length - $line.TrimStart().Length) -le $indent) { break }
            if ($line -match '^\s*package=(\S+)') { return $Matches[1] }
            if ($line -match 'admin=ComponentInfo\{([^/}]+)/') { $admin = $Matches[1] }
        }
        if ($admin) { return $admin }
    }
    return $null
}

# Ours, Other or None.
function Get-OwnerDecision([string] $Text, [string] $OurPackage) {
    $owner = Get-DeviceOwnerPackage $Text
    if (-not $owner) { return 'None' }
    if ($owner -eq $OurPackage) { return 'Ours' }
    return 'Other'
}

# Output of `adb install -r` -> Ok and, when not Ok, what it means.
function Get-InstallOutcome([string] $Text) {
    if ($Text -match '(?m)^\s*Success\s*$') { return [pscustomobject]@{ Ok = $true; Meaning = 'Installed.' } }
    $meaning = 'The install failed. The message above says why.'
    if ($Text -match 'INSTALL_FAILED_USER_RESTRICTED') {
        $meaning = 'The phone refused the install. Xiaomi: turn on "Install via USB" in Developer options (needs the Mi account and a SIM card), and tap Install if the phone asks.'
    }
    elseif ($Text -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE') {
        $meaning = 'A Novrin Kids signed with a different key is already on the phone. Uninstall it on the phone first, then run this again.'
    }
    elseif ($Text -match 'INSTALL_FAILED_VERSION_DOWNGRADE') {
        $meaning = 'The phone already has a newer Novrin Kids. Run this again without -ReleaseTag to use the latest release.'
    }
    elseif ($Text -match 'INSTALL_FAILED_INSUFFICIENT_STORAGE') {
        $meaning = 'The phone is out of storage. Free some space, then run this again.'
    }
    return [pscustomobject]@{ Ok = $false; Meaning = $meaning }
}

# Output of `adb shell dpm set-device-owner` -> Status Success, Failed or Unclear (the connection dropped, which
# also happens when it worked: Novrin Kids turns USB debugging off as soon as it becomes Device Owner).
function Get-DpmOutcome([string] $Text) {
    if ($Text -match '(?m)^\s*Success') {
        return [pscustomobject]@{ Status = 'Success'; Meaning = 'Novrin Kids is now the Device Owner.' }
    }
    if ([string]::IsNullOrWhiteSpace($Text) -or $Text -match '(?im)^\s*(adb: )?error: (closed|device offline|no devices|device .* not found|protocol fault)') {
        return [pscustomobject]@{ Status = 'Unclear'
            Meaning = 'The phone disconnected while the command ran. It may have worked (Novrin Kids switches USB debugging off once it is in charge).' }
    }
    $meaning = 'Android refused. The message above says why.'
    if ($Text -match 'already some accounts') {
        $meaning = 'An account is still signed in somewhere on the phone (Settings > Accounts). Remove it and try again.'
    }
    elseif ($Text -match 'several users|already .*users') {
        $meaning = 'There is still an extra user (Second space, Dual apps / App twin or Guest). Remove it and try again.'
    }
    elseif ($Text -match 'device owner .* is already set|already has a device owner|already provisioned') {
        $meaning = 'The phone already has a Device Owner or counts as already set up. Only a factory reset clears that.'
    }
    elseif ($Text -match 'Unknown admin') {
        $meaning = 'Novrin Kids is not installed on the phone (or is a different build). Run this again so it installs first.'
    }
    elseif ($Text -match 'SecurityException') {
        $meaning = 'The phone blocked the command. Xiaomi: turn on "USB debugging (Security settings)" in Developer options (needs the Mi account and a SIM card), then try again.'
    }
    return [pscustomobject]@{ Status = 'Failed'; Meaning = $meaning }
}

# The SHA-256 a SHA256SUMS file lists for one file name, or $null.
function Get-ExpectedHash([string] $SumsText, [string] $FileName) {
    foreach ($line in (Split-Lines $SumsText)) {
        if ($line -match '^([0-9a-fA-F]{64}) [ *](.+?)\s*$' -and $Matches[2] -eq $FileName) {
            return $Matches[1].ToLowerInvariant()
        }
    }
    return $null
}

# ---------------------------------------------------------------------------------------------------------------
# Self-test
# ---------------------------------------------------------------------------------------------------------------

function Invoke-SelfTest {
    $script:TestsPassed = 0
    $script:TestsFailed = 0
    function Check([string] $Name, [bool] $Ok) {
        if ($Ok) { $script:TestsPassed++; Write-Host "ok   - $Name" }
        else { $script:TestsFailed++; Write-Host "FAIL - $Name" }
    }

    $accountsPresent = @"
User UserInfo{0:Owner:c13}:
  Accounts: 3
    Account {name=someone@example.com, type=com.google}
    Account {name=mi-user, type=com.xiaomi}
    Account {name=WhatsApp, type=com.whatsapp}

  Active Sessions: 0

  RegisteredServicesCache: 3 services
    ServiceInfo: AuthenticatorDescription {type=com.google}, ComponentInfo{com.google.android.gms/com.google.android.gms.auth.authenticator.GoogleAuthenticatorService}, uid 10150
"@
    $accountsAbsent = @"
User UserInfo{0:Owner:c13}:
  Accounts: 0

  Active Sessions: 0

  RegisteredServicesCache: 3 services
    ServiceInfo: AuthenticatorDescription {type=com.google}, ComponentInfo{com.google.android.gms/com.google.android.gms.auth.authenticator.GoogleAuthenticatorService}, uid 10150
"@
    $accountsTwoUsers = @"
User UserInfo{0:Owner:c13}:
  Accounts: 1
    Account {name=someone@example.com, type=com.google}

User UserInfo{10:Second space:410}:
  Accounts: 1
    Account {name=someone@example.com, type=com.google}
"@
    $oneUser = "Users:`r`n`tUserInfo{0:Owner:c13} running`r`n"
    $twoUsers = "Users:`n`tUserInfo{0:Owner:c13} running`n`tUserInfo{10:Second space:410} running`n"
    $dualApps = "Users:`n`tUserInfo{0:Owner:c13} running`n`tUserInfo{999:XSpace:801} running`n"

    # Accounts
    $acc = @(Get-PhoneAccounts $accountsPresent)
    Check 'accounts present: three accounts parsed' ($acc.Count -eq 3)
    Check 'accounts present: Google account name and type' (@($acc | Where-Object { $_.Type -eq 'com.google' -and $_.Name -eq 'someone@example.com' }).Count -eq 1)
    Check 'accounts present: WhatsApp type' (@($acc | Where-Object { $_.Type -eq 'com.whatsapp' }).Count -eq 1)
    Check 'accounts present: authenticator list is not an account' (@($acc | Where-Object { $_.Name -like '*AuthenticatorDescription*' }).Count -eq 0)
    Check 'accounts absent: none parsed' (@(Get-PhoneAccounts $accountsAbsent).Count -eq 0)
    Check 'accounts in two users: same account listed once' (@(Get-PhoneAccounts $accountsTwoUsers).Count -eq 1)
    Check 'account dump recognised' ((Test-AccountDump $accountsAbsent) -and (Test-AccountDump $accountsPresent))
    Check 'adb error is not an account dump' (-not (Test-AccountDump 'error: no devices/emulators found'))
    Check 'friendly name: com.google' ((Get-AccountFriendlyName 'com.google') -eq 'Google account')
    Check 'friendly name: com.xiaomi' ((Get-AccountFriendlyName 'com.xiaomi') -eq 'Mi account (Xiaomi)')
    Check 'friendly name: com.whatsapp' ((Get-AccountFriendlyName 'com.whatsapp') -eq 'WhatsApp')
    Check 'friendly name: unknown type shown as is' ((Get-AccountFriendlyName 'com.example.app') -like '*com.example.app*')

    # Users
    Check 'one user parsed' (@(Get-PhoneUsers $oneUser).Count -eq 1)
    $two = @(Get-PhoneUsers $twoUsers)
    Check 'two users parsed' ($two.Count -eq 2 -and $two[1].Id -eq 10 -and $two[1].Name -eq 'Second space')

    # Blockers (what the account/user loop shows)
    $b = @(Get-SetupBlockers $accountsPresent $oneUser)
    Check 'blockers: three accounts, one user -> three lines' ($b.Count -eq 3)
    Check 'blockers: Google account named' (@($b | Where-Object { $_ -like '*Google account*someone@example.com*' }).Count -eq 1)
    Check 'blockers: no accounts, one user -> ready' (@(Get-SetupBlockers $accountsAbsent $oneUser).Count -eq 0)
    $b = @(Get-SetupBlockers $accountsAbsent $twoUsers)
    Check 'blockers: second space user named' ($b.Count -eq 1 -and $b[0] -like '*Second space*user 10*')
    $b = @(Get-SetupBlockers $accountsAbsent $dualApps)
    Check 'blockers: Xiaomi dual apps user named' ($b.Count -eq 1 -and $b[0] -like '*Dual apps*user 999*')
    $b = @(Get-SetupBlockers 'error: device offline' $oneUser)
    Check 'blockers: unreadable accounts is not ready' ($b.Count -eq 1 -and $b[0] -like 'Could not read*accounts*')
    $b = @(Get-SetupBlockers $accountsAbsent 'error: closed')
    Check 'blockers: unreadable users is not ready' ($b.Count -eq 1 -and $b[0] -like 'Could not read*users*')

    # adb devices
    $d = Get-DeviceDecision @(Get-AdbDevices "List of devices attached`r`n`r`n")
    Check 'devices: none' ($d.Status -eq 'None')
    $d = Get-DeviceDecision @(Get-AdbDevices "* daemon not running; starting now at tcp:5037`n* daemon started successfully`nList of devices attached`n`n")
    Check 'devices: daemon start lines ignored' ($d.Status -eq 'None')
    $d = Get-DeviceDecision @(Get-AdbDevices "List of devices attached`nABC123XYZ`tunauthorized`n`n")
    Check 'devices: unauthorized' ($d.Status -eq 'Unauthorized' -and $d.Message -like '*Allow*')
    $d = Get-DeviceDecision @(Get-AdbDevices "List of devices attached`nABC123XYZ`tdevice`nDEF456UVW`tdevice`n")
    Check 'devices: two phones -> stop' ($d.Status -eq 'Multiple')
    $d = Get-DeviceDecision @(Get-AdbDevices "List of devices attached`nABC123XYZ`tdevice`n`n")
    Check 'devices: one ready phone' ($d.Status -eq 'Ready' -and $d.Serial -eq 'ABC123XYZ')
    $d = Get-DeviceDecision @(Get-AdbDevices "List of devices attached`nABC123XYZ`toffline`n")
    Check 'devices: offline -> wait' ($d.Status -eq 'NotReady')

    # Device owner
    $policyHead = "Current Device Policy Manager state:`n  Immutable state:`n    mHasFeature=true`n    mIsWatch=false`n"
    $ownerOurs = $policyHead + "  Device Owner: `n    admin=ComponentInfo{org.novrin.kids/org.novrin.kids.admin.NovrinAdminReceiver}`n    name=`n    package=org.novrin.kids`n    isOrganizationOwnedDevice=true`n    User ID: 0`n`n  Enabled Device Admins (User 0, provisioningState: 3):`n    org.novrin.kids/.admin.NovrinAdminReceiver:`n"
    $ownerOther = $policyHead + "  Device Owner: `n    admin=ComponentInfo{com.example.mdm/com.example.mdm.AdminReceiver}`n    name=`n    package=com.example.mdm`n    User ID: 0`n`n"
    $ownerNone = $policyHead + "  Profile Owner (User 10): `n    admin=ComponentInfo{com.example.work/com.example.work.Receiver}`n    name=`n    package=com.example.work`n`n  Enabled Device Admins (User 0, provisioningState: 0):`n    com.google.android.gms/com.google.android.gms.mdm.receivers.MdmDeviceAdminReceiver:`n"
    Check 'device owner: ours' ((Get-OwnerDecision $ownerOurs $Package) -eq 'Ours')
    Check 'device owner: other app' ((Get-OwnerDecision $ownerOther $Package) -eq 'Other')
    Check 'device owner: other app package named' ((Get-DeviceOwnerPackage $ownerOther) -eq 'com.example.mdm')
    Check 'device owner: absent (profile owner and admins ignored)' ((Get-OwnerDecision $ownerNone $Package) -eq 'None')

    # dpm set-device-owner
    $o = Get-DpmOutcome "Success: Device owner set to package ComponentInfo{org.novrin.kids/org.novrin.kids.admin.NovrinAdminReceiver}`nActive admin set to component {org.novrin.kids/org.novrin.kids.admin.NovrinAdminReceiver}`n"
    Check 'dpm: Success' ($o.Status -eq 'Success')
    $o = Get-DpmOutcome "Exception occurred while executing 'set-device-owner':`njava.lang.IllegalStateException: Not allowed to set the device owner because there are already some accounts on the device.`n`tat com.android.server.devicepolicy.DevicePolicyManagerService.enforceCanSetDeviceOwnerLocked(DevicePolicyManagerService.java:9143)`n"
    Check 'dpm: accounts error -> failed, explained' ($o.Status -eq 'Failed' -and $o.Meaning -like '*account*')
    $o = Get-DpmOutcome "java.lang.IllegalStateException: Not allowed to set the device owner because there are already several users on the device.`n"
    Check 'dpm: users error -> failed, explained' ($o.Status -eq 'Failed' -and $o.Meaning -like '*extra user*')
    $o = Get-DpmOutcome "java.lang.IllegalArgumentException: Unknown admin: ComponentInfo{org.novrin.kids/org.novrin.kids.admin.NovrinAdminReceiver}`n"
    Check 'dpm: unknown admin -> failed, explained' ($o.Status -eq 'Failed' -and $o.Meaning -like '*not installed*')
    $o = Get-DpmOutcome "java.lang.SecurityException: Neither user 2000 nor current process has android.permission.MANAGE_DEVICE_ADMINS.`n"
    Check 'dpm: security exception -> Xiaomi toggle' ($o.Status -eq 'Failed' -and $o.Meaning -like '*Security settings*')
    $o = Get-DpmOutcome 'error: closed'
    Check 'dpm: connection dropped -> unclear' ($o.Status -eq 'Unclear')
    Check 'dpm: no output -> unclear' ((Get-DpmOutcome '').Status -eq 'Unclear')

    # adb install
    Check 'install: Success' ((Get-InstallOutcome "Performing Streamed Install`r`nSuccess`r`n").Ok)
    $i = Get-InstallOutcome "Performing Streamed Install`nadb: failed to install x.apk: Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]`n"
    Check 'install: Xiaomi restriction explained' ((-not $i.Ok) -and $i.Meaning -like '*Install via USB*')

    # SHA256SUMS
    $sums = "66e60496fd47e1825814a39f63c50e4ee4439bdf97f739301bbb433755bac961  NovrinKids-Android-v0.2.0.apk`n01bb2b088b1ecd34be182aef5365a9d6de1743803950a9933c5172c48272dba7  NovrinParent-Android-v0.2.0.apk`n"
    Check 'sums: hash found by file name' ((Get-ExpectedHash $sums 'NovrinKids-Android-v0.2.0.apk') -eq '66e60496fd47e1825814a39f63c50e4ee4439bdf97f739301bbb433755bac961')
    Check 'sums: missing file -> null' ($null -eq (Get-ExpectedHash $sums 'NovrinKids-Android-v9.9.9.apk'))

    $total = $script:TestsPassed + $script:TestsFailed
    if ($script:TestsFailed -gt 0) {
        Write-Host "Self-test FAILED: $($script:TestsFailed) of $total checks failed."
        exit 1
    }
    Write-Host "Self-test passed: $total of $total checks."
    exit 0
}

if ($SelfTest) { Invoke-SelfTest }

# ---------------------------------------------------------------------------------------------------------------
# Talking to the parent, the network and the phone
# ---------------------------------------------------------------------------------------------------------------

function Write-Step([string] $Number, [string] $Text) {
    Write-Host ''
    Write-Host ('[{0}/9] {1}' -f $Number, $Text) -ForegroundColor Cyan
}
function Write-Info([string] $Text) { Write-Host "      $Text" }
function Write-Good([string] $Text) { Write-Host "      $Text" -ForegroundColor Green }
function Write-Attention([string] $Text) { Write-Host "      $Text" -ForegroundColor Yellow }
function Stop-Setup([string] $Text) {
    Write-Host ''
    Write-Host "STOPPED: $Text" -ForegroundColor Red
    Write-Host 'Nothing else was changed. Fix the problem above, then run this again; it carries on from where it got to.'
    exit 1
}

function Get-Sha256([string] $Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }

function Save-Url([string] $Url, [string] $Path) {
    $part = "$Path.part"
    Invoke-WebRequest -UseBasicParsing -Uri $Url -OutFile $part
    Move-Item -LiteralPath $part -Destination $Path -Force
}

# Runs adb and returns its exit code and all output (stdout and stderr) as one string. Windows PowerShell 5.1
# turns a native program's stderr into errors, so they must not stop the script here.
function Invoke-Adb([string[]] $Arguments) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = & $script:Adb @Arguments 2>&1 | ForEach-Object { "$_" }
        $code = $LASTEXITCODE
    }
    finally { $ErrorActionPreference = $previous }
    [pscustomobject]@{ Code = $code; Text = (@($output) -join "`n") }
}

function Invoke-PhoneShell([string[]] $Command) { Invoke-Adb (@('-s', $script:Serial, 'shell') + $Command) }

function Start-PhoneWindow {
    if ($script:Mirror -and -not $script:Mirror.HasExited) { return }
    $arguments = @('-s', $script:Serial, '--stay-awake', '--no-audio', '--max-size=1280', '--window-title="Child phone - Novrin setup"')
    $script:Mirror = Start-Process -FilePath $script:Scrcpy -ArgumentList $arguments -WorkingDirectory $script:ScrcpyDir -PassThru
}

# ---------------------------------------------------------------------------------------------------------------
# The steps
# ---------------------------------------------------------------------------------------------------------------

[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
$ProgressPreference = 'SilentlyContinue'   # the progress bar makes Invoke-WebRequest many times slower in 5.1
$script:Mirror = $null

Write-Host 'Novrin Kids: set up a phone that is already in use (nothing on the phone is erased).' -ForegroundColor Cyan
Write-Host 'Press Ctrl+C at any time to stop. Running this again later carries on from where it got to.'

try {
    # 1. scrcpy and adb
    Write-Step 1 "Getting the phone tools (scrcpy $ScrcpyVersion, which includes adb)"
    $work = Join-Path $env:LOCALAPPDATA 'Novrin\phone-setup'
    New-Item -ItemType Directory -Path $work -Force | Out-Null
    $zip = Join-Path $work $ScrcpyZipName
    $script:ScrcpyDir = Join-Path $work "scrcpy-win64-$ScrcpyVersion"
    $script:Adb = Join-Path $script:ScrcpyDir 'adb.exe'
    $script:Scrcpy = Join-Path $script:ScrcpyDir 'scrcpy.exe'
    $marker = Join-Path $script:ScrcpyDir 'novrin-verified-sha256.txt'
    if ((Test-Path -LiteralPath $zip) -and (Get-Sha256 $zip) -eq $ScrcpySha256) {
        Write-Info 'Already downloaded and checked.'
    }
    else {
        Write-Info 'Downloading about 12 MB from github.com/Genymobile/scrcpy ...'
        Save-Url $ScrcpyZipUrl $zip
        $actual = Get-Sha256 $zip
        if ($actual -ne $ScrcpySha256) {
            Remove-Item -LiteralPath $zip -Force
            Stop-Setup "The scrcpy download does not match its known fingerprint (expected $ScrcpySha256, got $actual). It was deleted. Try again later."
        }
        Write-Info 'Download checked (SHA-256 matches).'
    }
    $ready = (Test-Path -LiteralPath $marker) -and (Test-Path -LiteralPath $script:Adb) -and (Test-Path -LiteralPath $script:Scrcpy) -and
        ((Get-Content -LiteralPath $marker -Raw).Trim() -eq $ScrcpySha256)
    if (-not $ready) {
        if (Test-Path -LiteralPath $script:ScrcpyDir) {
            if (Test-Path -LiteralPath $script:Adb) { Invoke-Adb @('kill-server') | Out-Null }
            Remove-Item -LiteralPath $script:ScrcpyDir -Recurse -Force
        }
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        [System.IO.Compression.ZipFile]::ExtractToDirectory($zip, $work)
        if (-not ((Test-Path -LiteralPath $script:Adb) -and (Test-Path -LiteralPath $script:Scrcpy))) {
            Stop-Setup "The scrcpy zip did not contain adb.exe and scrcpy.exe in $($script:ScrcpyDir)."
        }
        Set-Content -LiteralPath $marker -Value $ScrcpySha256 -Encoding ASCII
    }
    $env:ADB = $script:Adb   # scrcpy uses the same adb
    Write-Good "Ready in $work"

    # 2. Novrin Kids
    Write-Step 2 'Getting the Novrin Kids app'
    if (-not $ReleaseTag) {
        $latest = Invoke-RestMethod -UseBasicParsing -Uri "https://api.github.com/repos/$Repo/releases/latest"
        $ReleaseTag = [string]$latest.tag_name
        Write-Info "Latest release: $ReleaseTag"
    }
    if ($ReleaseTag -notmatch '^[A-Za-z0-9._-]+$') { Stop-Setup "Not a release name: $ReleaseTag" }
    $apkName = "NovrinKids-Android-$ReleaseTag.apk"
    $apk = Join-Path $work $apkName
    $releaseBase = "https://github.com/$Repo/releases/download/$ReleaseTag"
    $sumsPath = Join-Path $work "SHA256SUMS-android-$ReleaseTag.txt"
    Save-Url "$releaseBase/SHA256SUMS-android.txt" $sumsPath
    $expectedApk = Get-ExpectedHash (Get-Content -LiteralPath $sumsPath -Raw) $apkName
    if (-not $expectedApk) { Stop-Setup "Release $ReleaseTag does not list $apkName in SHA256SUMS-android.txt." }
    if ((Test-Path -LiteralPath $apk) -and (Get-Sha256 $apk) -eq $expectedApk) {
        Write-Info 'Already downloaded and checked.'
    }
    else {
        Write-Info "Downloading $apkName (about 26 MB) ..."
        Save-Url "$releaseBase/$apkName" $apk
        $actual = Get-Sha256 $apk
        if ($actual -ne $expectedApk) {
            Remove-Item -LiteralPath $apk -Force
            Stop-Setup "The app download does not match the release's SHA256SUMS-android.txt (expected $expectedApk, got $actual). It was deleted."
        }
    }
    Write-Good "$apkName checked (SHA-256 matches the release)."

    # 3. One phone, allowed
    Write-Step 3 'Waiting for the phone (plugged in by USB, USB debugging on, this laptop allowed)'
    $lastMessage = ''
    while ($true) {
        $listing = Invoke-Adb @('devices')
        $decision = Get-DeviceDecision @(Get-AdbDevices $listing.Text)
        if ($decision.Status -eq 'Ready') { break }
        if ($decision.Status -eq 'Multiple') { Stop-Setup $decision.Message }
        if ($decision.Message -ne $lastMessage) { Write-Attention $decision.Message; Write-Info '(Checking again every few seconds ...)'; $lastMessage = $decision.Message }
        Start-Sleep -Seconds 3
    }
    $script:Serial = $decision.Serial
    Write-Good $decision.Message

    # 4. The phone's screen on the laptop
    Write-Step 4 'Opening the phone''s screen in a window on this laptop'
    Start-PhoneWindow
    Write-Info 'A window called "Child phone - Novrin setup" shows the phone. Click and type in it to use the phone.'
    Write-Info '(A black log window opens with it; leave it open. On Xiaomi, clicks only work once "USB debugging (Security settings)" is on.)'

    # 5. Device Owner already?
    Write-Step 5 'Checking whether the phone already has a Device Owner'
    $policy = Invoke-PhoneShell @('dumpsys', 'device_policy')
    $owner = Get-OwnerDecision $policy.Text $Package
    if ($owner -eq 'Other') {
        Stop-Setup ("Another app ({0}) is already in charge of this phone (Device Owner). Android only replaces it with a factory reset; this USB method cannot." -f (Get-DeviceOwnerPackage $policy.Text))
    }

    if ($owner -eq 'Ours') {
        Write-Good 'Novrin Kids is already the Device Owner. Skipping straight to the setup code.'
    }
    else {
        Write-Info 'No Device Owner yet. Good.'

        # 6. Install (before accounts go: Xiaomi's "Install via USB" may need the Mi account)
        Write-Step 6 'Installing Novrin Kids on the phone'
        Write-Info 'If the phone asks whether to install, tap Install (in the phone window, or ask the person with the phone).'
        $install = Invoke-Adb @('-s', $script:Serial, 'install', '-r', $apk)
        $installed = Get-InstallOutcome $install.Text
        if (-not $installed.Ok) {
            Write-Host $install.Text
            Stop-Setup $installed.Meaning
        }
        Write-Good 'Novrin Kids is installed.'

        # 7. Accounts and users
        Write-Step 7 'Removing the accounts and extra users (Android needs none at the moment of setup)'
        Write-Info 'Removing an account from the phone does NOT delete its apps, photos or files.'
        Write-Info 'Back up WhatsApp first: WhatsApp > Settings > Chats > Chat backup > Back up.'
        Write-Info 'Remove accounts in: Settings > Accounts (Xiaomi: Settings > Accounts & sync). Tap each one > More/Remove account.'
        Write-Info 'Xiaomi Second space / Dual apps and any Guest user must be deleted or turned off too.'
        Write-Attention 'After setup Novrin Kids blocks account changes in Settings ("Account changes blocked"), so check you can live without'
        Write-Attention 'the Google and Mi accounts until a parent can allow that; apps such as WhatsApp sign in from inside the app.'
        while ($true) {
            Start-PhoneWindow
            $accounts = Invoke-PhoneShell @('dumpsys', 'account')
            $users = Invoke-PhoneShell @('pm', 'list', 'users')
            $blockers = @(Get-SetupBlockers $accounts.Text $users.Text)
            if ($blockers.Count -eq 0) { break }
            Write-Host ''
            Write-Attention ('Still to do ({0}):' -f $blockers.Count)
            foreach ($b in $blockers) { Write-Info "- $b" }
            [void](Read-Host '      Press Enter to check again (Ctrl+C to stop)')
        }
        Write-Good 'No accounts and only one user on the phone. Ready.'

        # 8. Device Owner
        Write-Step 8 'Making Novrin Kids the Device Owner'
        $dpm = Invoke-PhoneShell @('dpm', 'set-device-owner', $AdminComponent)
        $outcome = Get-DpmOutcome $dpm.Text
        if ($outcome.Status -eq 'Unclear') {
            Start-Sleep -Seconds 2
            $check = Invoke-PhoneShell @('dumpsys', 'device_policy')
            if ((Get-OwnerDecision $check.Text $Package) -eq 'Ours') { $outcome = Get-DpmOutcome 'Success' }
        }
        switch ($outcome.Status) {
            'Success' { Write-Good $outcome.Meaning }
            'Unclear' {
                Write-Host $dpm.Text
                Write-Attention $outcome.Meaning
                Write-Attention 'Look at the phone: open Novrin Kids. If it offers "Enter setup code", it worked; carry on below.'
                Write-Attention 'If it says it is not set up as Device Owner, plug the phone in again and run this script again.'
            }
            default {
                Write-Host $dpm.Text
                Stop-Setup $outcome.Meaning
            }
        }
    }

    # 9. Open the app; what is left
    Write-Step 9 'Opening Novrin Kids on the phone'
    $open = Invoke-PhoneShell @('am', 'start', '-n', $LaunchActivity)
    if ($open.Text -match 'Error|Exception|error:') {
        Write-Attention 'Could not open it from here (the phone has probably switched USB debugging off, which Novrin Kids does on purpose).'
        Write-Attention 'Ask the person with the phone to open Novrin Kids from the home screen.'
    }
    else { Write-Good 'Novrin Kids is open on the phone.' }

    Write-Host ''
    Write-Host 'What is left:' -ForegroundColor Cyan
    Write-Info '1. In Novrin Parent, open the child''s page and tap "Add <name>''s phone or laptop" to get an 8-digit setup code.'
    Write-Info '2. On the phone, in Novrin Kids, tap "Enter setup code" and type it (in the phone window, or read it out).'
    Write-Info '   The phone window closes by itself when Novrin Kids turns USB debugging off; that is expected.'
    Write-Info '3. Sign the accounts back in: WhatsApp, Telegram and similar from inside each app. Google and Mi accounts go in'
    Write-Info '   Settings > Accounts; if "Add account" is blocked by the admin, that is Novrin Kids'' "Account changes blocked".'
    Write-Info '4. Turn off USB debugging (Settings > Developer options) if it is still on, and unplug the phone.'
    Write-Info '   Then check the phone shows up in Novrin Parent.'
    exit 0
}
catch {
    Write-Host ''
    Write-Host "STOPPED: $($_.Exception.Message)" -ForegroundColor Red
    Write-Host 'If this is a network problem, check the laptop is online and run this again; finished steps are not repeated.'
    exit 1
}
