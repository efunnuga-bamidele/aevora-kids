# Installing Aevora Kids on a Windows laptop

This guide is for the parent. It takes about 10 minutes. You install once per laptop; a laptop shared by several
children gets one run of the installer per child.

## Before you start

You need:

- **Your own administrator account** on the laptop, with a password the children do not know. This is the account
  you install from. The children must never have an administrator account.
- **The child's Windows account name** (for example `tobi`). If the child does not have an account yet, the
  installer creates one as a standard user; you choose its password.
- **The laptop's offline unlock secret:** 40 characters made of `0`–`9` and `a`–`f`. It is the same secret your
  parent app uses to make the 6-digit unlock codes for this laptop. In this early version, whoever set up your
  family's Aevora account gives it to you; later the laptop will receive it by itself when it is linked to your
  account. Keep it private: anyone who has it can make unlock codes.

## Install

1. **Sign in to the laptop with your administrator (parent) account.**

2. **Download the release zip** `aevora-windows-win-x64.zip` from the Aevora Kids releases page (or the link you
   were sent). If the browser warns that the file "isn't commonly downloaded", see
   [If Windows or the browser warns you](#if-windows-or-the-browser-warns-you).

3. **Unzip it.** In File Explorer, right-click the zip, choose **Extract All...**, and extract it to your
   Downloads folder. You get a folder that contains `install.ps1`, `uninstall.ps1`, an `agent` folder and a `tray`
   folder.

4. **Open PowerShell as administrator.** Click Start, type `PowerShell`, right-click **Windows PowerShell** and
   choose **Run as administrator**. Click **Yes** when Windows asks.

5. **Go to the unzipped folder** (change the path if you extracted it somewhere else):

   ```powershell
   cd "$env:USERPROFILE\Downloads\aevora-windows-win-x64"
   ```

6. **Run the installer** as one line. Put in your child's account name and the laptop's secret:

   ```powershell
   Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force; .\install.ps1 -ChildUser tobi -ChildPassword (Read-Host -AsSecureString "Password for tobi") -TotpSecretHex 0123456789abcdef0123456789abcdef01234567
   ```

   - PowerShell asks for the child's password; type it (nothing shows while you type) and press Enter.
   - If the child's account **already exists**, leave out `-ChildPassword (...)`. Its password is not changed.
   - `Set-ExecutionPolicy -Scope Process ...` only lets this one PowerShell window run the installer; it changes
     nothing else.
   - **Another child on the same laptop:** run the same line again with that child's name and the same secret.

7. The installer prints a summary ending with `Aevora Kids is installed.` If it stops with a red message instead,
   read the message: it says what to fix (for example, a child account that is an administrator must first be
   changed to **Standard User** in Settings > Accounts > Other users).

## Check that it worked

- In the same PowerShell window run:

  ```powershell
  Get-Service AevoraAgent
  ```

  The **Status** column must say **Running**.
- Sign out, and sign in as the child. After a few seconds the Aevora icon appears in the notification area at the
  bottom right of the screen (click the **^** arrow if it is hidden). Clicking it shows the earned time and the
  "Ask for more time" and unlock boxes.
- If the child was already signed in during the installation, the child must sign out and in again once for the
  icon to appear.

## Next: set the rules

The installer starts with the built-in rules: WhatsApp Desktop, Phone Link and web.whatsapp.com are blocked, and
nothing else is limited yet. To choose fun apps, blocked apps and sites, study time and bedtime, edit
`C:\ProgramData\Aevora\rules.json`: start Notepad with **Run as administrator**, open that file, and follow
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

The Aevora Kids program is **not yet code-signed**, so Windows and browsers do not recognise its publisher yet.
Signing through the SignPath Foundation is planned; until then you may see one of these warnings. Only continue if
you downloaded the zip from the Aevora Kids releases page or the link you were given.

- **Browser: "...isn't commonly downloaded"** or similar: choose **Keep** (in Edge: **...** > **Keep** >
  **Show more** > **Keep anyway**).
- **"Windows protected your PC" (Microsoft Defender SmartScreen):** click **More info**, check the file name, then
  click **Run anyway**.
- **PowerShell: "...is not digitally signed"** or "running scripts is disabled": you left out
  `Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force;` at the start of the line in step 6.

The installer removes the "downloaded from the internet" mark from the installed programs, so the child does not
see these warnings when the tray starts.

## Uninstall

In PowerShell opened with **Run as administrator**, in the unzipped folder:

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force; .\uninstall.ps1
```

This removes everything listed below, including the rules and the fun-time balance. The child's Windows account is
kept, because deleting it would also delete the child's files; to delete it as well, run
`Remove-LocalUser -Name tobi`.

---

## Technical details: every change `install.ps1` makes

All steps are idempotent: running the script again repairs or upgrades the installation and keeps `rules.json`.
The script uses only Windows PowerShell 5.1 built-ins (`Microsoft.PowerShell.LocalAccounts`, CIM, `sc.exe`).

**Checks before anything changes** (the script stops with a message if one fails):

- The process is elevated (member of Administrators with an elevated token), and 64-bit.
- `agent\Aevora.Agent.exe` and `tray\Aevora.Tray.exe` exist next to the script.
- `-TotpSecretHex` is exactly 40 hexadecimal characters.
- `-ChildUser` is not the account running the script.
- If `-ChildUser` exists, it is **not** a direct member of the local Administrators group (checked by SID). The
  script refuses rather than demoting the account. If it does not exist, `-ChildPassword` was given.

**Changes**, in order:

| # | What | Detail |
|---|---|---|
| 1 | Child account | If missing: `New-LocalUser` (password never expires, account never expires, description "Aevora Kids child account (standard user)"), then added to the local **Users** group (`S-1-5-32-545`) if not already a member. Never added to Administrators. An existing account is not otherwise changed. |
| 2 | Stop the old version | If the `AevoraAgent` service exists it is stopped; running `Aevora.Tray` processes (all sessions) are closed, so their files can be replaced. |
| 3 | Program folder | `-InstallDir` (default `C:\Program Files\Aevora`) created. ACL: owner Administrators, inheritance off, SYSTEM and Administrators Full control, Users Read & execute, inherited by everything inside. `agent\*` copied to `<InstallDir>\Agent`, `tray\*` to `<InstallDir>\Tray`; every file and folder inside reset to inherit only (owner Administrators); the Mark-of-the-Web (`Zone.Identifier` stream) removed with `Unblock-File`. Refused if the folder is a junction or symbolic link. |
| 4 | Data folder | `%ProgramData%\Aevora` created. ACL: owner Administrators, inheritance off, SYSTEM and Administrators Full control only, inherited by the files (the same ACL the service re-applies at every start). Every file in it except `secrets.json` and `rules.json` reset to inherit only, owner Administrators. An existing folder that is not ours (not owned by SYSTEM or Administrators, a link inside it, or itself a junction, symbolic link or file: a child may have created it before installation) is never walked or changed inside, because a child could swap it or something in it for a junction to a system folder. The installer and the service open the item at that name once, without following links, and work only through that handle: a link or file is deleted by name (a link's target is untouched); a real folder gets owner Administrators and a SYSTEM + Administrators ACL on itself only, and is renamed aside, unopened, to `%ProgramData%\Aevora.untrusted-<UTC time>`; then a new folder is created. The service records a `tamper` event naming the renamed folder. Check what is in it, then delete it. |
| 5 | `secrets.json` | `%ProgramData%\Aevora\secrets.json` = `{ "totp_secret_hex": "<secret in lower case>" }` (UTF-8, no BOM). ACL set on the empty file before the secret is written: owner Administrators, inheritance off, **SYSTEM and Administrators Full control only**. Overwritten on every run. |
| 6 | `rules.json` | If missing: the default file shown in [WINDOWS_RULES_FORMAT.md](WINDOWS_RULES_FORMAT.md#the-default-file-written-by-the-installer) with `child_accounts: ["<ChildUser>"]`. If present and the child is not in `child_accounts`: the child is appended and the file rewritten (formatting is not preserved). If present but not readable by Windows PowerShell's `ConvertFrom-Json` (for example it has comments): left unchanged, with a warning. |
| 7 | Service | `AevoraAgent`, display name "Aevora Kids Agent", program `"<InstallDir>\Agent\Aevora.Agent.exe"` (quoted). Created with `New-Service`, or for an existing service the program path updated with `Win32_Service.Change`. Then `sc.exe config AevoraAgent start= auto obj= LocalSystem` (automatic start, delayed start off, runs as LocalSystem). |
| 8 | Recovery | `sc.exe failure AevoraAgent reset= 86400 actions= restart/5000/restart/5000/restart/5000` (restart 5 s after each failure; count resets after a day) and `sc.exe failureflag AevoraAgent 1` (the same actions when the service stops itself with an error code). |
| 9 | Service permissions | `sc.exe sdset AevoraAgent D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCLCSWLORC;;;IU)(A;;CCLCSWLORC;;;SU)S:(AU;FA;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;WD)`. SYSTEM and Administrators keep the Windows default rights (Administrators can stop, reconfigure and delete it). Interactive and service-logon users can only query it: no start, stop, pause, configure, delete, or user-defined control. No Deny entries (an elevated administrator also carries the Interactive SID). The full explanation is in the comment above `$ServiceSddl` in `install.ps1`. |
| 10 | Safe Mode | Registry keys `HKLM\SYSTEM\CurrentControlSet\Control\SafeBoot\Minimal\AevoraAgent` and `HKLM\SYSTEM\CurrentControlSet\Control\SafeBoot\Network\AevoraAgent`, default value `Service` (REG_SZ), so the service also starts in Safe Mode and Safe Mode with Networking. |
| 11 | Tray at sign-in | `HKLM\Software\Microsoft\Windows\CurrentVersion\Run`, value `AevoraTray` (REG_SZ) = `"<InstallDir>\Tray\Aevora.Tray.exe"`. It starts for every account that signs in; the rules apply only to the accounts in `child_accounts`. |
| 12 | Start | `Start-Service AevoraAgent`, then a summary. |

**Changes the service itself makes while it runs** (not the script): it re-applies the data-folder and
`secrets.json` ACLs at every start; writes `ledger.json`, `requests.json` and `events.json` in
`%ProgramData%\Aevora`; and keeps a marked block (`# BEGIN Aevora ...` to `# END Aevora`) of blocked sites in
`C:\Windows\System32\drivers\etc\hosts`.

**`uninstall.ps1`** (refuses to run unless elevated) reverses all of it: closes the tray, stops and deletes the
service (`sc.exe delete`), deletes both SafeBoot keys and the `AevoraTray` Run value, removes the service's block
from the hosts file, and deletes `-InstallDir` and `%ProgramData%\Aevora`. It keeps the child accounts. Running it
again when nothing is installed does nothing.
