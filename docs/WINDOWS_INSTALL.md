# Installing Novrin Kids on a Windows laptop

This guide is for the parent. It takes about 10 minutes. You install once per laptop, and each laptop
belongs to one child (the setup code you get in Novrin Parent is for that child).

## Before you start

You need:

- **Your own administrator account** on the laptop, with a password the children do not know. This is the account
  you install from. The children must never have an administrator account.
- **The child's Windows account name** (for example `tobi`). The account must already exist as a **Standard User**.
  If it does not, create it first: Settings > Accounts > Other users > Add account > "I don't have this person's
  sign-in information" > "Add a user without a Microsoft account", then choose the name and a password.
- **A setup code from Novrin Parent:** in the Novrin Parent app open **Devices**, tap **Add device**, pick the
  child and **Windows**. The app shows an 8-digit code such as `1234 5678`. It is valid for **30 minutes** and works
  **once**, so get it just before you run the installer. The installer uses it to link the laptop to your family
  and receive the laptop's keys (stored in a file only administrators can read).
- **Internet on the laptop** while the installer runs.

## Install

1. **Sign in to the laptop with your administrator (parent) account.**

2. **Download the release zip** `NovrinKids-Windows-<version>.zip` (for example `NovrinKids-Windows-v0.1.0.zip`) from the
   [Novrin Kids releases page](https://github.com/efunnuga-bamidele/novrin-kids/releases/latest). If the browser warns
   that the file "isn't commonly downloaded", see
   [If Windows or the browser warns you](#if-windows-or-the-browser-warns-you). Optional check: the release also has
   `SHA256SUMS.txt`; `Get-FileHash .\NovrinKids-Windows-<version>.zip` should print the same SHA-256 as the zip's line.

3. **Unzip it.** In File Explorer, right-click the zip, choose **Extract All...**, and extract it to your
   Downloads folder. You get a folder named like the zip that contains `Install-NovrinKids.ps1`, `install.ps1`,
   `uninstall.ps1`, `SHA256SUMS.txt`, an `agent` folder and a `tray` folder.

4. **Open PowerShell as administrator.** Click Start, type `PowerShell`, right-click **Windows PowerShell** and
   choose **Run as administrator**. Click **Yes** when Windows asks.

5. **Go to the unzipped folder** (change the name or path if you extracted it somewhere else):

   ```powershell
   cd "$env:USERPROFILE\Downloads\NovrinKids-Windows-<version>"
   ```

6. **Run the installer** as one line. Put in your child's account name and the setup code (keep the quotes):

   ```powershell
   powershell -ExecutionPolicy Bypass -File .\Install-NovrinKids.ps1 -ChildUser tobi -EnrolCode "1234 5678"
   ```

   `Install-NovrinKids.ps1` removes the "downloaded from the internet" mark from the extracted files, checks that you
   are running as administrator, checks every file against `SHA256SUMS.txt` (it stops without installing anything if a
   file is missing, changed or unexpected), and then runs `install.ps1` with the same details.

   - The child's account must already exist (see [Before you start](#before-you-start)); its password is not changed.
     (`-ChildPassword` only works when you run `install.ps1` directly, not through this one line.)
   - The code can be typed with or without the space. The installer checks all the local things first, then sends
     the code, and only installs once the code has been accepted.
   - `-ExecutionPolicy Bypass` only applies to this one PowerShell run; it changes nothing else.
   - To only check the files without installing, add `-WhatIfVerifyOnly`.

7. The installer prints a summary ending with `Novrin Kids is installed.` If it stops with a red message instead,
   read the message: it says what to fix (for example, a child account that is an administrator must first be
   changed to **Standard User** in Settings > Accounts > Other users). Nothing is installed when it stops before
   the setup code is accepted. The messages about the setup code are:

   | Message | What to do |
   |---|---|
   | `That setup code did not work. Check the 8 numbers and run the line again. ...` | Check the numbers. If it still fails, the code was used or is more than 30 minutes old: in Novrin Parent, find this laptop (it says Waiting to be set up), tap **Get a new code** and run the line with the new code. If it already shows Active but this laptop is not linked, tap **Remove device** there and use Add a device, Windows. |
   | `Too many wrong codes were tried. Wait 10 minutes, then run the line again. ...` | Wait 10 minutes, then run the line again. If your code is more than 30 minutes old by then, tap **Get a new code** on this laptop in Novrin Parent and use the new code. |
   | `Could not reach Novrin: this laptop needs internet for setup. ...` | Connect the laptop to Wi-Fi and run the line again. The code still works for 30 minutes from when it was made. |
   | `Novrin had a problem linking this laptop (HTTP ...)` or `Novrin's answer was incomplete ...` | Wait a minute and run the line again with the same code; it still works for 30 minutes from when it was made. |
   | `A setup code has 8 numbers. Check it and type it again ...` | Copy the code again; keep the quotes around it. Spaces and dashes in it are fine. |
   | `This laptop is not linked yet ...` | Add `-EnrolCode "<code>"` with a code from Novrin Parent. |

## Running the installer again

Running the installer again (to repair or upgrade, or for another child) keeps the laptop's link to your family:
if `C:\ProgramData\Novrin\secrets.json` from an earlier run is there, it is kept and no setup code is needed or
used (`-EnrolCode` can be left out; a code you add anyway is ignored, with a warning). After an **uninstall** that
file is gone, so installing again needs a new setup code. If the data folder was not made by the installer (for
example a child created it before installation), it is moved aside, its contents are not trusted, and a new code
is needed.

## Check that it worked

- In the same PowerShell window run:

  ```powershell
  Get-Service NovrinAgent
  ```

  The **Status** column must say **Running**.
- Sign out, and sign in as the child. After a few seconds the Novrin icon appears in the notification area at the
  bottom right of the screen (click the **^** arrow if it is hidden). Clicking it shows the earned time and the
  "Ask for more time" and unlock boxes.
- If the child was already signed in during the installation, the child must sign out and in again once for the
  icon to appear.
- At bedtime (a scheduled bedtime slot, or the parent's "bedtime on"), and while the parent has sent "lock", the tray
  locks Windows and shows a full-screen Novrin screen in the child's account ("It's bedtime. Novrin will unlock at
  06:00."). The child cannot close it; it goes away when bedtime ends, the parent unlocks, or the parent's 6-digit
  offline unlock code is typed on it. A parent's (administrator) account is never locked. Running out of fun time
  does not lock the laptop: only fun programs are closed, so study programs still work.
- While locked, Novrin closes every program except the ones in `always`, Windows itself, and a built-in set of
  assistive and input tools that stay open so the lock screen can be read and the unlock code typed: Windows speech
  (`sapisvr.exe`), the touch keyboard (`TabTip.exe`), and the NVDA and JAWS screen readers when installed under
  `Program Files` or `Program Files (x86)`. Other assistive tools can be added to `always` in the rules.
  Known limits: a game re-stamped with a fake version resource as, for example, `Zoom.exe` could count as `always`
  if Zoom is always-allowed; and administrator programs started inside the child's session are closed during lock.
- If the child ends the Novrin tray (for example with Task Manager), the service starts it again in the child's
  account, so the lock screen, the time left and the unlock box come back. It waits a minute after sign-in (the tray
  starts by itself then) and a minute after each restart, restarts it at most 3 times in 10 minutes and then at most
  once every 5 minutes. It records a tamper event when a tray that was running in this sign-in is gone at two checks
  in a row (5 seconds apart), on the first restart of a burst and when restarts slow down, and once when a tray it
  started closes at once because another program holds its lock. A tray that never came up after sign-in is started
  without a tamper event, and a session that is signing out (or shutting down) is left alone until the next sign-in.
  It only does this in child accounts, never in a parent's, and only starts the tray from the protected install folder.
  It checks that the tray process exists, not that it responds: a tray that is suspended (for example with a debugger
  or a process tool) is not restarted.

## Next: set the rules

The installer starts with the built-in rules: WhatsApp Desktop, Phone Link and web.whatsapp.com are blocked, and
nothing else is limited yet. To choose fun apps, blocked apps and sites, study time and bedtime, edit
`C:\ProgramData\Novrin\rules.json`: start Notepad with **Run as administrator**, open that file, and follow
[WINDOWS_RULES_FORMAT.md](WINDOWS_RULES_FORMAT.md). Changes apply within a few seconds; no restart is needed.

## Make the laptop harder to get around (optional, recommended)

- **Set a BIOS/UEFI password and turn off booting from USB.** Without this, someone could start the laptop from a
  USB stick or reset it outside Windows and skip all controls. The menu opens with a key pressed right after
  switching on (often F2, F10, F12, Del or Esc; it differs by maker). Set a **supervisor/administrator password**,
  set the boot order to the internal disk only, and disable USB/network boot. Write the password down and keep it
  somewhere safe: a forgotten BIOS password can be hard to reset.
- Keep **Windows Update** on under your account.
- Never tell the children your administrator password, and do not leave your account signed in.

## If Windows or the browser warns you

The Novrin Kids program is **not yet code-signed**, so Windows and browsers do not recognise its publisher yet.
Signing through the SignPath Foundation is planned; until then you may see one of these warnings. Only continue if
you downloaded the zip from the Novrin Kids releases page or the link you were given.

- **Browser: "...isn't commonly downloaded"** or similar: choose **Keep** (in Edge: **...** > **Keep** >
  **Show more** > **Keep anyway**).
- **"Windows protected your PC" (Microsoft Defender SmartScreen):** click **More info**, check the file name, then
  click **Run anyway**.
- **PowerShell: "...is not digitally signed"** or "running scripts is disabled": you left out
  `powershell -ExecutionPolicy Bypass -File` at the start of the line in step 6.

The installer removes the "downloaded from the internet" mark from the installed programs, so the child does not
see these warnings when the tray starts.

## Automatic updates

The laptop updates itself, about once a day, when it is on normal (not metered) Wi-Fi or a cable. Nobody at the
laptop has to do anything, and the child cannot stop or undo it.

**To see which version a laptop runs:** sign in with your administrator account, open PowerShell and run
`Get-Content C:\ProgramData\Novrin\update\health.json` (it shows `"Version": "0.3.1"`, for example; `0.0.0` means a
test build that does not update itself). The program folder also shows it: `C:\Program Files\Novrin\v0.3.1` is the
version in use after an automatic update.

**How safe it is.** Updates come only from this project's GitHub releases page, over HTTPS, and only a newer version
is ever installed (never an older one, never a test release). The download is checked against the release's
`SHA256SUMS.txt` before anything is unpacked; that check catches a broken or changed download, but because the list
lives on the same release it does **not** protect against someone who takes over the GitHub account. Everything is
downloaded, checked and unpacked in folders only administrators can change.

Details:

- **When.** 10 minutes after the service starts, then at most once a day, and only on a connection Windows reports
  as unmetered (Wi-Fi or Ethernet not set as metered). Metered, roaming, near or over a data limit, or unknown: no
  check and no download. Set a mobile hotspot's Wi-Fi to **Metered connection** in Windows Settings so it is never
  used for updates.
- **What.** The latest published release of this repository only, with a plain `vMAJOR.MINOR.PATCH` tag that is
  newer than the running version. Drafts, prereleases and tags with a suffix (`v0.3.0-rc1`) are skipped. The zip
  (`NovrinKids-Windows-<tag>.zip`, about 96 MB) is downloaded to `%ProgramData%\Novrin\update` and checked against the
  SHA-256 in the same release's `SHA256SUMS.txt`; a mismatch is refused and deleted. Download addresses are built from
  the fixed repository and tag, not taken from GitHub's answer; at most 5 redirects, HTTPS only; size limits 1 MB
  (release answer), 64 KB (sums), 300 MB (zip). The zip is checked and unpacked through one handle that no one else can
  write to, and an entry that would land outside its folder is refused. The service re-secures
  `%ProgramData%\Novrin\update` at every start (SYSTEM and Administrators only; a folder that is not its own is moved
  aside). The updater only takes a tag from its plan and works out the folder itself, refuses anything not newer than
  the running version, and runs `sc.exe` from `System32` by full path. Partial and old downloads are
  deleted. A release that fails here is not downloaded again (until a newer one is published): a checksum
  mismatch, a zip or unpacked size over the limits, a zip without the agent or tray, a tag the updater refuses, or a
  version that had to be rolled back.
- **How.** The new version is extracted to its own folder, `<InstallDir>\v<version>` (for example
  `C:\Program Files\Novrin\v0.3.0`). The running agent then starts itself as an updater (as SYSTEM), which stops the
  service (ending its process if it has not stopped within a minute), points the service and the tray's sign-in
  entry at the new folder, and starts the service. If the previous version cannot be stopped or the path cannot be
  changed, it is started again and the same release is tried at the next daily check. The new version
  is kept only if it has reported healthy and is still running, without having crashed, 2 minutes after the switch
  (at the latest 3 minutes). Otherwise both are pointed back at the previous folder first, the new version is stopped
  (or its process ended if it does not stop), and the previous version is started again; the new folder is deleted
  only once the service is confirmed to run from the previous one. A tray sign-in entry that did not exist before the
  update is removed again. If the service path cannot be restored, the service is still started. A zip that would unpack to more than 1 GB is
  refused. No program file is overwritten: the previous version's folder is kept, older version folders are removed (except
  one a Novrin program, such as a tray left open, still runs from).
  The rules, fun-time balance, keys and enrolment in `%ProgramData%\Novrin` are not touched. A tray that is open keeps
  running; the new tray starts at the next sign-in.
- **If the PC restarts in the middle.** Just before the switch the updater writes
  `%ProgramData%\Novrin\update\pending.json` (tag, previous service path and tray entry, time of the switch; written
  through to disk) and creates the SYSTEM scheduled task `\Novrin\AgentRollBack`, which runs the previous program with
  `--roll-back` every minute and 3 minutes after each boot (on battery too); keeping or rolling back the new version
  removes both. If the updater is ended before that (a restart or power cut during the 2-minute check), they stay.
  `--roll-back` then rolls back once the service has stopped and the PC has been up at least 3 minutes (a new version
  that fails at start stops after the Service Control Manager's start timeout), or 15 minutes after the switch (or at
  once if the clock moved back); a new version that does run also starts the previous program `--roll-back` itself 15
  minutes after the switch. The service's own recovery is not used for this: Windows runs it only for a service that
  started and then failed, not for one whose process ends while starting. The tag is recorded as failed (not
  installed again until a newer release) only if the new version never reported healthy after the switch; otherwise
  it is tried again at the next check. If `pending.json` is there but unreadable (a power cut while writing), the
  previous program still rolls back when the service points into another version folder. `--roll-back` only acts as
  SYSTEM or an administrator, never while an updater runs (the updater holds `update\updater.lock`, a file in a folder
  only SYSTEM and administrators can open), only for a previous program that exists inside the install folder, and
  only while the service still points at the new version; otherwise it removes the file and the task and starts the
  service. A file left from an update the service no longer runs is removed at the next start. Known limit: if the
  task cannot be created (for example a child made a task of that name first), the update still goes ahead without it,
  and a new version that fails at start after a restart mid-update is not rolled back automatically; reinstall with
  `install.ps1`.
  Another known limit: a child who cuts the power during every 2-minute check keeps a good release from landing (it is
  tried again at each daily check, and the old version keeps protecting the PC meanwhile); so does marking the Wi-Fi as
  metered, since updates download only on unmetered connections.
- **Where to look.** Event Viewer, Windows Logs, Application, source `Novrin.Agent` (every step), and
  `%ProgramData%\Novrin\update\update.log` (the updater's steps).
- **Versions.** Release builds carry the tag's version (`release.yml` passes `/p:Version`). Builds made any other way
  are `0.0.0` and never update themselves, unless an administrator creates an empty file
  `%ProgramData%\Novrin\update\force`.
- Running `install.ps1` again still works: it points the service and the tray back at `<InstallDir>\Agent` and
  `<InstallDir>\Tray`.

## Uninstall

In PowerShell opened with **Run as administrator**, in the unzipped folder:

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force; .\uninstall.ps1
```

This removes everything listed below, including the rules, the fun-time balance and the laptop's keys (to install
again you need a new setup code). The child's Windows account is
kept, because deleting it would also delete the child's files; to delete it as well, run
`Remove-LocalUser -Name tobi`.

---

## Technical details: every change `install.ps1` makes

All steps are idempotent: running the script again repairs or upgrades the installation and keeps `rules.json`.
The script uses only Windows PowerShell 5.1 built-ins (`Microsoft.PowerShell.LocalAccounts`, CIM, `sc.exe`).

**Checks before anything changes** (the script stops with a message if one fails):

- The process is elevated (member of Administrators with an elevated token), and 64-bit.
- `agent\Novrin.Agent.exe` and `tray\Novrin.Tray.exe` exist next to the script.
- `-EnrolCode`, if given, is 8 digits once spaces are removed.
- `-ChildUser` is not the account running the script.
- If `-ChildUser` exists, it is **not** a direct member of the local Administrators group (checked by SID). The
  script refuses rather than demoting the account. If it does not exist, `-ChildPassword` was given.
- **Enrolment**, last, so a refused install does not use up the code. If `%ProgramData%\Novrin` passes the
  data-folder trust checks (row 4) and its `secrets.json` is JSON with a non-empty `device_id`, that file is kept
  and nothing is sent. Otherwise `-EnrolCode` is required and the script calls
  `POST https://thvgyskqesvrnzcjzviw.supabase.co/functions/v1/enrol-device` (header `apikey` = the public
  publishable key, `$SupabaseKey` at the top of the script; TLS 1.2) with
  `{"code": "<8 digits>", "platform": "windows", "model": "<Win32_ComputerSystem.Model>"}`, as in
  [specs/DEVICE_SYNC.md](specs/DEVICE_SYNC.md) section 1. HTTP 400 → "That setup code is wrong or has expired...",
  429 → "Too many tries; wait 10 minutes.", no response → "This laptop needs internet for setup.". The answer must
  hold `device_id, child_id, email, password, hotp_secret_hex, totp_secret_hex, command_key_hex, parent_numbers,
  time_zone`.
- `-SecretsFile <path>` (**for CI and testing only**) replaces the call: the given file, which must be JSON with a
  `device_id`, is copied instead. It cannot be combined with `-EnrolCode`, and an existing enrolment still wins.

**Changes**, in order:

| # | What | Detail |
|---|---|---|
| 1 | Child account | If missing: `New-LocalUser` (password never expires, account never expires, description "Novrin Kids child account (standard user)"), then added to the local **Users** group (`S-1-5-32-545`) if not already a member. Never added to Administrators. An existing account is not otherwise changed. |
| 2 | Stop the old version | If the `NovrinAgent` service exists it is stopped; running `Novrin.Tray` processes (all sessions) are closed, so their files can be replaced. |
| 3 | Program folder | `-InstallDir` (default `C:\Program Files\Novrin`) created. ACL: owner Administrators, inheritance off, SYSTEM and Administrators Full control, Users Read & execute, inherited by everything inside. `agent\*` copied to `<InstallDir>\Agent`, `tray\*` to `<InstallDir>\Tray`; every file and folder inside reset to inherit only (owner Administrators); the Mark-of-the-Web (`Zone.Identifier` stream) removed with `Unblock-File`. Refused if the folder is a junction or symbolic link. |
| 4 | Data folder | `%ProgramData%\Novrin` created. ACL: owner Administrators, inheritance off, SYSTEM and Administrators Full control only, inherited by the files (the same ACL the service re-applies at every start). Every file in it except `secrets.json` and `rules.json` reset to inherit only, owner Administrators. An existing folder that is not ours (not owned by SYSTEM or Administrators, a link inside it, or itself a junction, symbolic link or file: a child may have created it before installation) is never walked or changed inside, because a child could swap it or something in it for a junction to a system folder. The installer and the service open the item at that name once, without following links, and work only through that handle: a link or file is deleted by name (a link's target is untouched); a real folder gets owner Administrators and a SYSTEM + Administrators ACL on itself only, and is renamed aside, unopened, to `%ProgramData%\Novrin.untrusted-<UTC time>`; then a new folder is created. The service records a `tamper` event naming the renamed folder. Check what is in it, then delete it. |
| 5 | `secrets.json` | `%ProgramData%\Novrin\secrets.json` = every field of the enrolment answer (or the `-SecretsFile` contents), UTF-8 without BOM. ACL set on the empty file before the secrets are written: owner Administrators, inheritance off, **SYSTEM and Administrators Full control only**; the file is written in place (never replaced by a moved file), so it keeps that ACL, which is re-applied afterwards. An existing enrolled file (see the checks above) is kept as it is and only its ACL re-applied. |
| 6 | `rules.json` | If missing: the default file shown in [WINDOWS_RULES_FORMAT.md](WINDOWS_RULES_FORMAT.md#the-default-file-written-by-the-installer) with `child_accounts: ["<ChildUser>"]`. If present and the child is not in `child_accounts`: the child is appended and the file rewritten (formatting is not preserved). If present but not readable by Windows PowerShell's `ConvertFrom-Json` (for example it has comments): left unchanged, with a warning. |
| 7 | Service | `NovrinAgent`, display name "Novrin Kids Agent", program `"<InstallDir>\Agent\Novrin.Agent.exe"` (quoted). Created with `New-Service`, or for an existing service the program path updated with `Win32_Service.Change`. Then `sc.exe config NovrinAgent start= auto obj= LocalSystem` (automatic start, delayed start off, runs as LocalSystem). |
| 8 | Recovery | `sc.exe failure NovrinAgent reset= 86400 actions= restart/5000/restart/5000/restart/5000` (restart 5 s after each failure; count resets after a day) and `sc.exe failureflag NovrinAgent 1` (the same actions when the service stops itself with an error code). |
| 9 | Service permissions | `sc.exe sdset NovrinAgent D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCLCSWLORC;;;IU)(A;;CCLCSWLORC;;;SU)S:(AU;FA;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;WD)`. SYSTEM and Administrators keep the Windows default rights (Administrators can stop, reconfigure and delete it). Interactive and service-logon users can only query it: no start, stop, pause, configure, delete, or user-defined control. No Deny entries (an elevated administrator also carries the Interactive SID). The full explanation is in the comment above `$ServiceSddl` in `install.ps1`. |
| 10 | Safe Mode | Registry keys `HKLM\SYSTEM\CurrentControlSet\Control\SafeBoot\Minimal\NovrinAgent` and `HKLM\SYSTEM\CurrentControlSet\Control\SafeBoot\Network\NovrinAgent`, default value `Service` (REG_SZ), so the service also starts in Safe Mode and Safe Mode with Networking. |
| 11 | Tray at sign-in | `HKLM\Software\Microsoft\Windows\CurrentVersion\Run`, value `NovrinTray` (REG_SZ) = `"<InstallDir>\Tray\Novrin.Tray.exe"`. It starts for every account that signs in; the rules apply only to the accounts in `child_accounts`. |
| 12 | Start | `Start-Service NovrinAgent`, then a summary. |

**Changes the service itself makes while it runs** (not the script): it re-applies the data-folder and
`secrets.json` ACLs at every start; writes `ledger.json`, `requests.json` and `events.json` in
`%ProgramData%\Novrin`; and keeps a marked block (`# BEGIN Novrin ...` to `# END Novrin`) of blocked sites in
`C:\Windows\System32\drivers\etc\hosts`.

**`uninstall.ps1`** (refuses to run unless elevated) reverses all of it: closes the tray, stops and deletes the
service (`sc.exe delete`), deletes both SafeBoot keys and the `NovrinTray` Run value, removes the service's block
from the hosts file, and deletes `-InstallDir` and `%ProgramData%\Novrin`. It keeps the child accounts. Running it
again when nothing is installed does nothing.
