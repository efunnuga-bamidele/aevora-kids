# Aevora Kids for Windows: `rules.json` and `secrets.json`

The Windows agent service (`AevoraAgent`) reads two files from `%ProgramData%\Aevora` (normally `C:\ProgramData\Aevora`):

| File | What it holds | Who can read it | Who can change it |
|---|---|---|---|
| `rules.json` | The rules: which accounts are children, which apps are fun or blocked, the schedule, blocked sites, fun-time limits | Everyone (read only) | Administrators and SYSTEM |
| `secrets.json` | The offline unlock secret | Administrators and SYSTEM only | Administrators and SYSTEM |

This page describes both files exactly as the code reads them: `AgentRules` in
`apps/windows/src/Aevora.Agent.Core/AgentRules.cs` and `AgentHost` in `apps/windows/src/Aevora.Agent/AgentHost.cs`.
Edit them as the parent (administrator) account, for example with Notepad started with **Run as administrator**.

## `rules.json`

### General parsing rules

- **Property names are snake_case and case-sensitive** (`child_accounts`, not `ChildAccounts` or `childAccounts`).
  A property with any other spelling is ignored.
- Unknown properties are ignored.
- A missing property keeps its default (shown in the tables below).
- `//` and `/* */` comments and trailing commas are allowed.
- `null` for an object, list, list entry or text value is treated as if it were left out (its default applies, and a
  `null` entry in a list is skipped). A `null` number or weekday makes the file invalid (see below).
- **When it is read:** at service start, and again within about 2 seconds of the file's last-write time changing.
  - If the file cannot be read or is not valid JSON **while the service is running**, the service logs an error and
    keeps the rules it already had.
  - If the file is broken **when the service starts**, the built-in defaults apply. The default `child_accounts` is
    empty, so those defaults apply to every account that is **not a local administrator** until the file is fixed
    (the parent's admin account is never affected).
  - If the file does not exist, the built-in defaults apply (same caveat).

### Top level

| Property | Type | Default | Meaning |
|---|---|---|---|
| `version` | integer | `1` | Format version. Write `1`. The agent does not check it yet. |
| `child_accounts` | list of strings | `[]` | Windows account names the rules apply to (the user name only, without the PC name: `tobi`, not `LAPTOP\tobi`). Matching ignores case. **An empty list means every account that is not a local administrator** (administrators, such as the parent, are never affected), but always list the children. The installer adds `-ChildUser` here. |
| `apps` | object | all lists empty | App categories, see [`apps`](#apps). |
| `schedule` | list of objects | `[]` | Study and bedtime windows, see [`schedule`](#schedule). |
| `blocked_domains` | list of strings | `[]` | Extra websites to block for **every account on the PC** (the hosts file is machine-wide). See [`blocked_domains`](#blocked_domains). |
| `fun` | object | see below | Fun-time limits, see [`fun`](#fun). |
| `offline_unlock_minutes` | integer | `30` | How long fun apps are allowed after the child types a correct 6-digit offline unlock code into the tray. During that time fun minutes are not taken from the balance. |
| `time_zone` | string | `"Africa/Lagos"` | IANA time zone name used for **every** local-time decision: schedule windows, which daily cap applies, and when the day rolls over. The PC's own time-zone setting is ignored, because a standard account can change it. If the name is not known on the PC, a fixed UTC+01:00 zone (West Africa Time) is used. |

### `apps`

Four lists of **executable names**. Each entry is matched against the process name and against the
`OriginalFilename` and `InternalName` in the program's version information, so a game that was renamed or copied
still matches. Case does not matter and a trailing `.exe` is optional, so `Minecraft.exe`, `minecraft` and
`MINECRAFT` are the same entry. Do not write a folder path: only the file name counts.

| Property | Meaning in this version |
|---|---|
| `always` | Always allowed. |
| `study` | Study apps. Allowed at all times (the agent does not restrict them). |
| `fun` | Fun apps. They may run only when **all** of these hold: the schedule mode is `free` (no study or bedtime window is active), there is earned fun time left in the balance, and today's daily cap is not used up. A correct offline unlock code also allows them for `offline_unlock_minutes`. Otherwise they are closed within about 2 seconds. Each full minute in which any app the agent treats as fun (listed here, recognised by its version information, or unlisted in a user-writable folder, see below) runs in any child account's session spends one minute. |
| `blocked` | Never allowed for the child accounts; closed within about 2 seconds whenever they start. |

If one name is in more than one list, the first match in this order wins: **blocked** (including the built-in list
below), **always**, **study**, **fun**. If the process name and the version-information names match different
lists, the most restrictive wins: **blocked**, then **fun**, then **study** or **always**.

An app counts as **installed by an administrator** when it runs from a folder only administrators can change (the
Windows folder except user-writable parts such as `C:\Windows\Temp`, `Program Files`, `Program Files (x86)` and
Aevora's install folder) **and** the file is owned by SYSTEM, Administrators or TrustedInstaller. Some folders under
`Program Files` (a game launcher's, for example) can be written by standard accounts; a file a child copies there is
owned by the child's account and does not count.

An app in no list is allowed if an administrator installed it. **Unlisted apps anywhere else (your user folders,
Downloads, AppData, ProgramData, other folders on a drive, USB drives, or files a child account owns) count as fun
time**, and so does any program whose location cannot be read. For these apps the process name only counts for
`blocked` and `fun`: an `always` or `study` entry matches only through the program's version information, so a game
renamed to `winword.exe` in Downloads is still fun. Apps such as OneDrive, Zoom or Teams that install into your user
folders are recognised under `always` by their version information.

**Built-in blocked apps** (always blocked, whatever `rules.json` says): `whatsapp`, `whatsapp.root`,
`phoneexperiencehost`, `yourphone`, `yourphoneserver` (WhatsApp Desktop and Phone Link).

The agent never closes Windows services (session 0), programs in `C:\Windows\System32`, `C:\Windows\SysWOW64`,
`C:\Windows\SystemApps` or `C:\Windows\ImmersiveControlPanel`, `C:\Windows\explorer.exe`, or Aevora's own agent
and tray in its install folder, even if they are listed. These are recognised by their full path, never by name.

### `schedule`

Each entry is one time window:

| Property | Type | Meaning |
|---|---|---|
| `mode` | string | `"study"` or `"bedtime"` (case does not matter). Any other value makes the entry do nothing. |
| `days` | list of integers | ISO weekdays **on which the window starts**: Monday = `1`, Tuesday = `2` ... Saturday = `6`, Sunday = `7`. |
| `from` | string | Start time, 24-hour `"HH:mm"` with two digits each (`"07:30"`, not `"7:30"`). Inclusive. |
| `to` | string | End time, same format. Exclusive. |

- **Crossing midnight:** if `from` is later than `to` (for example `"21:00"` to `"06:00"`), the window runs from
  `from` on each listed day until `to` on the following morning. So `"days": [7]` with `"21:00"`–`"06:00"` covers
  Sunday 21:00 to Monday 06:00.
- If `from` equals `to`, the window is never active.
- Times are in the rules' `time_zone` (default `Africa/Lagos`), not the PC's time-zone setting.
- When windows overlap, **bedtime beats study, and study beats free**. Outside every window the mode is `free`.
- During `study` and `bedtime` windows fun apps are closed (unless an offline unlock is active). During `bedtime` no
  fun minutes are spent, even under an unlock.

### `blocked_domains`

Website names to block, such as `"tiktok.com"`. The agent writes them, together with the built-in
`web.whatsapp.com`, into a marked block of the Windows hosts file (`C:\Windows\System32\drivers\etc\hosts`) that
points them at `0.0.0.0` and `::`, and re-checks the file every minute.

- Write the exact host name. Blocking `tiktok.com` does **not** block `www.tiktok.com`; list both if needed.
- No `http://`, no paths, no wildcards. An entry that is not a plain host name (letters, digits, hyphens and dots, at
  least one dot) is silently ignored.
- The block is machine-wide: it applies to every account on the PC, the parent's included.

### `fun`

| Property | Type | Default | Meaning |
|---|---|---|---|
| `daily_cap_school_day` | integer | `120` | Most fun minutes that can be spent Monday to Friday. |
| `daily_cap_weekend` | integer | `180` | Most fun minutes that can be spent on Saturday and Sunday. |
| `rollover_cap` | integer | `60` | At the first check after midnight in `time_zone`, unspent balance above this many minutes is removed. |

Earned minutes (the balance) come from the learning apps, not from this file.

### Complete example

```json
{
  "version": 1,
  // Windows user names of the children on this laptop
  "child_accounts": ["tobi", "ada"],
  "apps": {
    "always": ["calc", "notepad"],
    "study": ["winword", "excel", "powerpnt"],
    "fun": ["minecraft.exe", "javaw", "robloxplayerbeta"],
    "blocked": ["telegram", "discord"]
  },
  "schedule": [
    // School-day homework time
    { "mode": "study", "days": [1, 2, 3, 4, 5], "from": "16:00", "to": "18:00" },
    // Bedtime on school nights: Sunday to Thursday, 21:00 until 06:00 the next morning
    { "mode": "bedtime", "days": [7, 1, 2, 3, 4], "from": "21:00", "to": "06:00" },
    // Later bedtime on Friday and Saturday nights
    { "mode": "bedtime", "days": [5, 6], "from": "22:30", "to": "07:00" }
  ],
  "blocked_domains": ["tiktok.com", "www.tiktok.com"],
  "fun": {
    "daily_cap_school_day": 60,
    "daily_cap_weekend": 120,
    "rollover_cap": 30
  },
  "offline_unlock_minutes": 30,
  "time_zone": "Africa/Lagos"
}
```

### The default file written by the installer

`install.ps1` writes this when `rules.json` does not exist yet (with the `-ChildUser` name filled in). It only spells
out the built-in defaults; nothing is fun, blocked (beyond the built-in list) or scheduled until you edit it.

```json
{
  "version": 1,
  "child_accounts": ["tobi"],
  "apps": { "always": [], "study": [], "fun": [], "blocked": [] },
  "schedule": [],
  "blocked_domains": [],
  "fun": { "daily_cap_school_day": 120, "daily_cap_weekend": 180, "rollover_cap": 60 },
  "offline_unlock_minutes": 30
}
```

If `rules.json` already exists, the installer only adds `-ChildUser` to `child_accounts` when it is missing, and
leaves everything else as it was.

### App lists from the parent's app (server sync)

Once the laptop is enrolled, the agent's sync (`SyncEngine` in `apps/windows/src/Aevora.Agent.Core/SyncEngine.cs`)
reads the child's `rule_set.app_categories` from the server, which maps each program name to `always`, `study`, `fun`
or `blocked`, and writes the result into `rules.json`.

- **When any server list is non-empty, the server's lists replace all four local `apps` lists.** A program listed
  only in the local file is no longer in any list (so its folder decides, as for any unlisted program). Entries with
  another category are ignored. When every server list is empty (the parent has not set up the child yet), the local
  lists stay as they are.
- Everything else in `rules.json` (`child_accounts`, `schedule`, `blocked_domains`, `fun`, `offline_unlock_minutes`,
  `time_zone`) is never changed by the sync.
- The server rules are applied only when their `updated_at` differs from the last one applied (kept in
  `sync_state.json`), or when the parent's app sends an `apply_rules` command. So a local edit of the `apps` lists
  stays until the parent next changes the child's rules.

**Parent commands run at most once.** The agent saves a command's id to `commands_run.json` before running it, and
acknowledges an id it has already saved without running it again. If that file cannot be saved, the command is not
run and not acknowledged, and is tried again at the next sync. If the agent stops (crash or power cut) after saving
the id but before running the command, that command is lost: at the next sync it is acknowledged as `done` without
having run. The parent sends it again if it did not take effect.

## `secrets.json`

```json
{ "totp_secret_hex": "3132333435363738393031323334353637383930" }
```

| Property | Type | Meaning |
|---|---|---|
| `totp_secret_hex` | string | The laptop's offline unlock secret (`device_secret.totp_secret`, 20 random bytes, see `docs/specs/SHARED_RULES.md` 1.2) written as **40 hexadecimal characters**. Upper or lower case both work. |

- The parent's app makes 6-digit codes from the same secret (TOTP, HMAC-SHA1, 30-second step); the child types a code
  into the tray's unlock box.
- Read **only when the service starts**. After changing it, restart the service (`Restart-Service AevoraAgent` as
  administrator).
- If the file is missing or unreadable, the service still runs, but offline unlock is turned off (the tray reports
  `not_enrolled`).
- The value above is the RFC 6238 test secret, shown only to illustrate the format. Never use it on a real laptop.

### Access control

| Object | Owner | Access (inheritance from the parent folder turned off) |
|---|---|---|
| `%ProgramData%\Aevora` (folder) | Administrators | SYSTEM: Full control; Administrators: Full control; Users: Read & execute. Inherited by the files in it. |
| `rules.json` and the agent's other data files (`ledger.json`, `requests.json`, `events.json`, `commands_run.json`, `sync_state.json`) | Administrators | Inherited from the folder only (no explicit entries). |
| `secrets.json` | Administrators | SYSTEM: Full control; Administrators: Full control. **Nothing else**, so a child account cannot read the secret. |

The installer sets these, and the service sets them again at every start (`FolderSecurity.SecureDataFolder`), so a
folder or file created or loosened by someone else is put back.
