# Device enrolment and sync (contract for all apps)

How a child's phone or laptop joins a family, receives commands and rules, and sends records back.
Novrin Parent, the Android app and the Windows program must all follow this document. Codes, earned time and
data decisions stay in `SHARED_RULES.md`; command signatures are tested by `shared/test-vectors/commands.json`.

Supabase project URL and publishable key are public values (they are in the parent app's bundle); every device
ships with them. All device requests carry the device's own session (see 2), so row-level security decides what it
can read and write.

## 1. Enrolment (one-time code)

1. **Parent** (Novrin Parent, Devices, Add device): picks the child and the platform. The app calls RPC
   `create_enrolment_code(p_child_id uuid, p_platform text)` which returns `(device_id uuid, code text,
   expires_at timestamptz)`. It creates the `device` row (`owner_status = 'pending'`) and a one-time code:
   - 8 digits, shown as `1234 5678`; valid **30 minutes**; usable **once**; stored only as a SHA-256 hash.
   - A new code for the same device replaces the old one.
   - **Re-use, don't pile up:** if the child already has a device of that platform with `owner_status = 'pending'`
     and no `auth_user_id`, the app calls `renew_enrolment_code(p_device_id)` on the newest such device instead of
     creating another one. If that device was set up in the meantime (`device not found or already enrolled`), it
     falls back to `create_enrolment_code`.
2. **Device** sends `POST {SUPABASE_URL}/functions/v1/enrol-device` with headers `apikey: <publishable key>`,
   `Content-Type: application/json` and body `{"code": "12345678", "platform": "android" | "windows", "model": "..."}`
   (spaces and dashes in the code are ignored; anything but 8 digits is HTTP 400 `{"error":"bad_request"}`).
3. **Edge function `enrol-device`** (runs with the service role, never exposed elsewhere; decision rules in
   `supabase/functions/enrol-device/decide.ts`):
   - records the attempt first, then refuses if more than 20 failed attempts were recorded in the last 10 minutes
     before it (all callers together), with HTTP 429 `{"error":"try_later"}`. Recording before counting means
     parallel requests see each other and cannot slip past the limit together; the record is removed again unless
     the answer is `bad_code`, so only refused codes count as failures;
   - reads the code row whose hash and platform match, its device, the device's secrets and the family's SMS
     numbers **before changing anything**: a read that fails is HTTP 500 `{"error":"server"}` and the code still
     works;
   - **enrol**: an unused, unexpired code of a `pending` device with no auth user. Marks the code used
     (atomically, so only one caller wins), creates an auth user `device-<device_id>.<8 random hex>@devices.novrin.invalid` (new for every attempt, so a user left behind by a failed attempt never blocks the device; clients only store it) with
     a random 32-byte password (base64url), email confirmed, and sets `device.auth_user_id`, `device.model`,
     `owner_status = 'active'` (any failure undoes the user and frees the code);
   - **still in progress**: the code was used less than **5 minutes** ago and its device is still `pending` with
     no auth user (another request with the same code, for example a quick retry, has not finished; or it lost the
     race to mark the code used). HTTP 500 `{"error":"server"}`, not counted as a failed attempt: both clients
     retry a server error, and the retry is answered by the rules here once the first request has finished;
   - **resume after a lost reply**: the same code again while it is still inside its original 30 minutes **and**
     at most **5 minutes** after it was used, for a device that this code made `active` and that has **never signed
     in** (its auth user's `last_sign_in_at` is null; a device signs in before its first heartbeat) **nor synced**
     (`last_seen` is null; only `device_heartbeat` sets it). A fresh password is set on that device's auth user and
     the same answer is returned, so a phone or laptop whose first reply was lost (timeout, dropped Wi-Fi) links with
     the same code. A device that has signed in or synced, a `lost` or `retired` one, an expired code or one used
     more than 5 minutes ago never qualifies (that is a failed attempt, `bad_code`), so whoever holds the code cannot
     take over a device that is already working;
   - anything else records a failed attempt and returns HTTP 400 `{"error":"bad_code"}`;
   - returns HTTP 200:

```json
{
  "device_id": "uuid", "child_id": "uuid",
  "email": "device-<uuid>.<8 hex>@devices.novrin.invalid", "password": "<base64url>",
  "hotp_secret_hex": "40 hex", "totp_secret_hex": "40 hex", "command_key_hex": "64 hex",
  "parent_numbers": ["+2348031234567"],
  "time_zone": "Africa/Lagos"
}
```

4. The device stores everything in its protected store (Android Keystore-encrypted settings; Windows
   `%ProgramData%\Novrin\secrets.json`, SYSTEM + Administrators only) and signs in.
5. **Re-enrolment** is refused by the device once it holds secrets (first enrolment wins, as for the QR extras).
   A parent who replaces a phone retires the old device (`owner_status = 'retired'`) and adds a new one.

Where the code comes from:
- **Android:** the provisioning QR's admin extras carry `novrin.enrol_code` (and no secrets any more). If
  enrolment fails during setup (no internet), the status screen offers "Enter setup code" (works once, until
  enrolled). The adb fallback uses the same screen.
- **Windows:** `install.ps1 -EnrolCode 12345678` (replaces the old raw-secret parameter); the installer calls the function and
  writes `secrets.json`. If offline, the installer fails with a clear message; nothing half-installed.

## 2. Device session

- Sign in: `POST {SUPABASE_URL}/auth/v1/token?grant_type=password` with `{email, password}`; keep the access and
  refresh tokens in the protected store; refresh with `grant_type=refresh_token` before expiry. If refresh fails,
  sign in again with the stored password.
- Every REST call: headers `apikey: <publishable key>`, `Authorization: Bearer <access token>`.

## 3. Sync cycle

A device syncs when online: every **60 s on Wi-Fi**, every **15 min on mobile data** (data is scarce), and at once
after boot, after enrolment and after an `apply_rules` command. Each cycle, in this order:

1. **Heartbeat:** `POST /rest/v1/rpc/device_heartbeat` `{"p_battery": 0-100 | null, "p_push_token": null, "p_protected": true | false | null}`.
   `p_protected` (optional) is true when the device's protections are really on: on Android, Device Owner with
   uninstall blocked. A phone set up from a downloaded APK reports false, and the parent app warns that it needs the
   factory-reset setup. null means not reported.
2. **Commands:** `GET /rest/v1/command?device_id=eq.<id>&status=eq.queued&order=created_at.asc` →
   for each: verify (section 4); if valid, run it and ack `done` (or `failed` if it ran but failed); if invalid
   (bad signature, expired, unknown kind, bad payload) ack `failed` and record a tamper event; a bad signature also
   texts a tamper alert to the parent numbers (Android, SHARED_RULES 1.3), once per command. Ack:
   `POST /rest/v1/rpc/device_ack_command` `{"p_command_id": "...", "p_status": "done" | "failed"}`.
   A command id already run is never run again (keep the last 500 ids).
3. **Rules:** fetch for the device's child and cache locally; use the cache when offline:
   - `rule_set?child_id=eq.<id>` (modes, app_categories, earn_rate, daily_caps, updated_at)
   - `data_rule?child_id=eq.<id>`
   - `parent_number?select=phone,can_send_sms_commands` (only `can_send_sms_commands = true` numbers are parent
     numbers for SMS; normalise and validate per SHARED_RULES 1.3)
   - `approved_contact?child_id=eq.<id>`
4. **Upload queue** (store-and-forward, oldest first, stop on the first network error and retry next cycle):
   - requests: `POST /rest/v1/request` `{child_id, kind, detail}` (status is always pending)
   - reward ledger: `POST /rest/v1/reward_ledger` `{child_id, kind, amount, reason, at, device_id}`
   - data usage: upsert `POST /rest/v1/data_usage?on_conflict=device_id,day,app,network` with
     `Prefer: resolution=merge-duplicates`, `{child_id, device_id, day, app, network, bytes}` (bytes = total for
     that day so far, not a delta)
   - messages (WhatsApp inbox, Android): `POST /rest/v1/message`
   Each queued item carries a client-generated UUID `id`, so a retried upload after a lost response is ignored
   (`Prefer: resolution=ignore-duplicates` on insert).

### 3.5 App and device controls, installed apps, location (Android)

`rule_set.device_controls` (fetched with the rules; absent or invalid fields take the default):

```json
{ "installs": "none|store|all", "usb_file_transfer": false, "camera": true, "safe_browsing": false,
  "apps": { "<package>": "off|banned" }, "protected_apps": ["<package>"] }
```

`installs` none blocks every install, store allows the Play Store only, all allows unknown sources too. `off` suspends
the app; `banned` hides it (`setApplicationHidden`), also when it is installed later: the phone re-applies the controls
on every sync and as soon as a package is added or replaced. `protected_apps` cannot be uninstalled. Novrin Kids itself
and the apps LOCK never suspends are never touched.

Installed apps, `device_app(device_id, package, label, system)`: the apps with a launcher icon plus the apps Novrin hid
for a ban (so their rows stay), never Novrin Kids; labels at most 200 characters. Upserted with
`POST /rest/v1/device_app?on_conflict=device_id,package` (`Prefer: resolution=merge-duplicates`), then
`DELETE /rest/v1/device_app?device_id=eq.<id>&package=not.in.(<packages>)` removes the apps gone. At most once per
24 hours unless the set changed; on mobile data only if never uploaded.

Location, `device_location(device_id, lat, lng, accuracy_m, at)`: written only for a `locate` command (section 4) with
`POST /rest/v1/device_location?on_conflict=device_id` (`Prefer: resolution=merge-duplicates`); `at` is the fix time,
ISO 8601 UTC. The phone never logs coordinates. On release the location permissions are handed back.

## 4. Commands and signatures

Kinds and payloads (payload values are **strings, integers or booleans only**; no floats, no nesting):

| kind | payload (besides `expires_at`) | device action |
|---|---|---|
| `lock` | — | same as SMS LOCK |
| `unlock` | — | same as SMS UNLOCK |
| `bedtime` | `on` (bool) | bedtime mode on/off |
| `bonus` | `minutes` (1–240) | add fun minutes (ledger `bonus`) |
| `data` | `mode` = `on` / `off` / `add`, `mb` (1–2048, only with `add`) | same as SMS DATA |
| `apply_rules` | — | sync rules now |
| `status` | — | heartbeat now |
| `setup_mode` | `minutes` (0–240) | Android: allow adding/removing accounts and USB debugging for `minutes` from when it runs; `0` ends setup mode now. Windows: no-op, acknowledged `done` |
| `release` | — (only `expires_at`; any other key is `bad_payload`) | Android: acknowledge it, lift every Novrin restriction and stop being Device Owner, so the phone is back to normal and Novrin Kids can be uninstalled. Windows: not supported, acknowledged `failed` (agent event: "not supported on Windows; use uninstall.ps1") |
| `locate` | — (only `expires_at`; any other key is `bad_payload`) | Android: find the phone (current fix, 30 s, else the freshest last-known one) and upsert `device_location`; acknowledged `done`, or `failed` when there is no fix. Windows: not supported |
| `approve_install` | `app_name` (string, 1–100 characters, no control characters), `minutes` (1–240), optional `package` (an Android package name); no other key | Android: lift the install block (`DISALLOW_INSTALL_APPS`) for `minutes` from when it runs, so the child can install the app the parent approved; the parent's `installs` setting still decides installs from files. The first new app installed (not an update, not Novrin) ends it: seen at once by the package receiver while the app runs, and otherwise against the package list saved when the window opened, on every re-apply (sync, boot, the end job) and a check every 3 minutes while it is open. The end time (a scheduled re-apply, plus every boot and sync) ends it too, as does a clock set back more than 5 minutes beyond the approved `minutes`. Windows: not supported |

Every payload has `expires_at` (ISO 8601 UTC, `YYYY-MM-DDTHH:MM:SSZ`), at most **24 h** after issue. A device
refuses a command after `expires_at` (device clock).

**Setup mode** (Android). Accounts and USB debugging are normally blocked. The phone turns setup mode on by itself
for 60 minutes after enrolment, so the family can sign Google and Mi accounts back in. A `setup_mode` command
restarts it for `minutes` counted from when the phone runs the command (a later command replaces the earlier
end time), or ends it at once with `0`. When it ends the blocks return; accounts already signed in stay. The parent
app sends it only to an active Android device, never a lost one.

**Release** (Android). Hands the phone back, for a test phone or one being passed on. The phone acknowledges the
command first (its last report to the server), then removes all of Novrin's restrictions and gives up Device
Owner; after that it no longer syncs or obeys commands. The parent app sends it only to an active Android device,
never a lost one, and the device row stays until the parent removes it. The command table has no reason column, so
the Windows agent's reason for `failed` is kept in its local event log; a laptop is removed with `uninstall.ps1`.

**Signature** (set by the parent app, which reads `device_secret.command_key`):

```
message   = "novrin-command-v1" + "\n" + id + "\n" + device_id + "\n" + kind + "\n" + canonical(payload)
signature = lowercase hex of HMAC-SHA256(key = command_key bytes, message as UTF-8)
canonical(payload) = JSON object, keys sorted by Unicode code point, no whitespace, standard JSON string escaping
                     (as JavaScript JSON.stringify), integers without decimals, true/false
```

The device compares signatures in constant time. `id` and `device_id` are lowercase UUID strings.

## 5. Codes the parent app shows

- **SMS command code:** the parent app increments `device_secret.hotp_counter` and computes HOTP(hotp_secret,
  new counter) (SHARED_RULES 1.1), shown with the SMS to send, e.g. `NOVRIN LOCK 123456`.
- **Offline unlock code:** TOTP(totp_secret, now), refreshed every 30 s.

## 6. Parent app writes (all through row-level security)

- `command` insert with signature (section 4).
- `request` decide: `status`, `decided_by`, `decided_at`; approving `more_time` also issues a `bonus` command to
  each active device of that child; approving `more_data` issues a `data add` command; approving `install_app` issues
  an `approve_install` command (`app_name` from the request, `minutes` 60, `package` only when the request has a valid
  one) to each active Android device of that child only, and with none the approval still stands and the parent is
  told there is no phone to send it to.
- `data_rule`, `rule_set`, `parent_number`, `approved_contact` edits; after an edit, an `apply_rules` command to each
  active device of the child.
