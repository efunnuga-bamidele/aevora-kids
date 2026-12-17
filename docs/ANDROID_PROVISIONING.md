# Setting up a child's Android phone with Novrin Kids

Novrin Kids runs as the phone's **Device Owner**. This is what lets it hold the parental controls firmly. Android only allows this on a phone that has just been factory reset, so setup means wiping the phone once.

Tested targets: Infinix Note 8 (Android 10) and Xiaomi Redmi 13C (Android 13/14).

> Novrin Parent shows the setup QR code when you add an Android device (Devices, Add a device). It builds it from the latest release's `provisioning-<tag>.json` (Part 2, "Release signing"); until a signed release is published it says "The phone app has not been published yet" and shows only the 8-digit code. CI debug builds use a fresh key on every run and **cannot** be used for QR setup.

---

## Part 1: For parents

### Before you start

- You need the phone, its charger, and Wi-Fi you can join (name and password).
- **Back up the phone first** (photos, contacts, chats). Setup erases everything.
- Remove any Google account from the phone before you reset it. If one is on the phone when the reset is done, Android will ask for that account's sign-in afterwards.
- Open **Novrin Parent** on your own phone and keep it ready. It shows the setup QR code.

### Steps

1. Back up the phone.
2. Factory reset it (Settings, then System or Additional settings, then Reset or Erase all data).
3. When the phone restarts at the **Welcome** screen, tap the same spot on the screen **6 times**. A QR scanner opens. (If asked, allow the camera or connect to Wi-Fi first.)
4. Connect to Wi-Fi if the phone asks.
5. In Novrin Parent, show the setup QR code. Scan it with the child's phone.
6. Wait while the phone downloads and installs Novrin Kids. Do not turn it off. This can take a few minutes.
7. When the phone shows the Novrin Kids screen, you are done.
8. Sign in a Google or Mi account within the first hour: the phone is in **setup mode** for 1 hour after setup, and adding accounts is blocked after that. If you miss it, open the phone in Novrin Parent (Devices) and tap **Allow for 1 hour** under Setup mode.

### Important warnings

- **The QR code contains a one-time setup code** (8 digits, valid 30 minutes, works once). It holds no secrets, but until it is used anyone with it could link their phone in place of your child's. Show it only at the moment of setup and do not share a photo of it.
- **If setup had no internet**, open Novrin Kids on the child's phone: under **Enter setup code**, type the 8-digit code shown in Novrin Parent (Devices, Add device) and tap **Set up**. The box disappears once the phone is linked.
- **Infinix (XOS):** battery saving can stop Novrin in the background. Novrin will ask to be excluded from battery optimisation. Say yes. If you skipped it: Settings, Battery, App battery management, Novrin Kids, No restrictions.
- **Xiaomi (MIUI / HyperOS):** the USB method may need extra switches, see the technical section.

### If the phone says "settings unreadable"

Very rarely the phone's secure storage can fail. Novrin then ignores every SMS command, so the phone can no longer be unlocked remotely, and the normal factory reset is blocked on purpose. The only way out is a **recovery-mode wipe**: switch the phone off, then hold Power + Volume Up until the recovery menu appears (Infinix and Xiaomi both use this), choose "Wipe data / factory reset", then set the phone up again with a new QR code. Everything on the phone is erased, so keep photos backed up.

### Phones set up with an older Novrin Kids build

Phones set up before the setup-code change (when the QR code itself carried the secrets) show "already set up" but never sync with Novrin Parent: they have no device account, and Novrin never enrols a phone twice. Factory reset such a phone and set it up again with a new QR code (Part 1). Back up photos first.

### Removing Novrin from a phone

For a test phone, or a phone you are giving or selling to someone else. The phone must be on and online.

1. In Novrin Parent, open the phone (Devices), go to **Manage device** and tap **Remove Novrin from this phone**, then **Yes, remove Novrin**.
2. When the phone next connects, it lifts every limit and stops being managed by Novrin Kids. The command shows as **Removed Novrin** in the command history.
3. On the phone, uninstall Novrin Kids from Settings, Apps. Then tap **Remove device** in Novrin Parent.

This is only offered for a phone in use, not one marked lost. If the phone can no longer go online, the only way to clear it is a recovery-mode wipe (see "settings unreadable" above), which erases everything on it.

### If the QR code does not work

Use the setup on the phone or the USB method (technical section below), or ask whoever set up the app for you.

---

## Part 2: Technical

### Identifiers

- Package: `org.novrin.kids`
- Admin component: `org.novrin.kids/.admin.NovrinAdminReceiver`
- APK source: a GitHub Release of `efunnuga-bamidele/novrin-kids`

### Admin extras (first-run settings)

Read by `apps/android/app/src/main/kotlin/org/novrin/kids/admin/Enrolment.kt` from the extras bundle. Only one key, a string. It is used once: if the phone is already enrolled (holds a HOTP secret) or its store cannot be read, it is ignored (re-enrolment needs a factory reset). Secrets and parent numbers are **not** read from the QR any more; they come from the enrolment response (`docs/specs/DEVICE_SYNC.md` section 1).

| Key | Value |
|---|---|
| `novrin.enrol_code` | The 8-digit one-time code from `create_enrolment_code` (spaces and dashes allowed, e.g. `1234 5678`). Kept in the encrypted store; the sync worker redeems it at `functions/v1/enrol-device` as soon as there is a network, retrying while offline or on a server error, and the status screen says it is linking by itself meanwhile. A rejected code (`bad_code`) is dropped and the status screen offers **Enter setup code** |

### QR code payload

A JSON object. Every key is `android.app.extra.` plus the name below:

| Field | Value |
|---|---|
| `PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME` | `org.novrin.kids/.admin.NovrinAdminReceiver` |
| `PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION` | HTTPS URL of the release APK, e.g. `https://github.com/efunnuga-bamidele/novrin-kids/releases/download/<tag>/<apk-file>` |
| `PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM` | URL-safe base64 of the SHA-256 of the APK signing certificate (see below) |
| `PROVISIONING_WIFI_SSID` | Wi-Fi name |
| `PROVISIONING_WIFI_PASSWORD` | Wi-Fi password |
| `PROVISIONING_WIFI_SECURITY_TYPE` | `WPA`, `WEP` or `NONE` |
| `PROVISIONING_SKIP_ENCRYPTION` | `true` or `false` |
| `PROVISIONING_ADMIN_EXTRAS_BUNDLE` | Object holding the `novrin.enrol_code` key above |

The release's `provisioning-<tag>.json` (below) sets the component name, download location, checksum, `PROVISIONING_SKIP_ENCRYPTION: false` (Android 10+ phones are always encrypted, so the flag has no effect) and the extras bundle with the placeholder `"ENROL_CODE"`. It has no Wi-Fi fields: Wi-Fi details are per home, and the phone asks to join Wi-Fi after the QR scan when they are absent.

Example (placeholders only, never commit real values):

```json
{
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": "org.novrin.kids/.admin.NovrinAdminReceiver",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": "https://github.com/efunnuga-bamidele/novrin-kids/releases/download/<tag>/<apk-file>",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM": "<url-safe-base64-sha256>",
  "android.app.extra.PROVISIONING_WIFI_SSID": "<ssid>",
  "android.app.extra.PROVISIONING_WIFI_PASSWORD": "<wifi-password>",
  "android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE": "WPA",
  "android.app.extra.PROVISIONING_SKIP_ENCRYPTION": true,
  "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE": {
    "novrin.enrol_code": "<8 digits>"
  }
}
```

Render this JSON as a QR code only on the parent's screen at setup time, and do not log or persist it.

### Computing the signature checksum

The checksum is of the **signing certificate**, not the APK file. With the Android build tools:

```sh
apksigner verify --print-certs app-release.apk
# look for: Signer #1 certificate SHA-256 digest: <hex>  (newer apksigner: V2 Signer: certificate SHA-256 digest: <hex>)

# convert that hex to URL-safe base64 (padding removed):
echo '<hex>' | xxd -r -p | base64 | tr '+/' '-_' | tr -d '='
```

Or straight from the keystore:

```sh
keytool -exportcert -alias <alias> -keystore <keystore> \
  | openssl dgst -sha256 -binary | openssl base64 | tr '+/' '-_' | tr -d '='
```

The value must come from the fixed release key. If the key changes, every QR code must be regenerated.

### Release signing

QR setup pins the signing certificate's checksum, so every release must be signed with one fixed key. The key lives only in GitHub Actions secrets and in the owner's offline backup; it is never committed.

**One time, on the owner's computer** (needs a JDK for `keytool`, and the `gh` CLI signed in):

```sh
scripts/make-android-keystore.sh            # default: ~/novrin-kids-release.jks
```

It asks for a password (not echoed, never written anywhere but the keystore), creates an RSA 4096 key valid 30 years with the alias the script prints, prints the keystore as base64, the exact `gh secret set` commands for the four secrets below, and the key's signature checksum. **Back up the keystore and its password offline.** If either is lost, no update can be signed with the same key, and every child's phone must be factory reset and set up again.

| Secret | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | The keystore file, base64 |
| `ANDROID_KEYSTORE_PASSWORD` | The keystore password |
| `ANDROID_KEY_ALIAS` | The alias the script prints |
| `ANDROID_KEY_PASSWORD` | The same password (PKCS12 keystores use one password) |

Gradle reads the signing config only from environment variables (`ANDROID_KEYSTORE_PATH` plus the last three above); `.github/workflows/release-android.yml` decodes the keystore secret to a temporary file for the build and deletes it afterwards. Without them, `assembleRelease` gives an unsigned APK.

**Making a release:** push a tag such as `v0.2.0` to publish a release, or run the `android-release` workflow by hand with a `tag` input to get a **draft prerelease** (its download URL only works once the release is published). The workflow stops at its first step, before building anything, if any of the four secrets is missing. Otherwise it runs the tests, builds the signed APK, checks it with `apksigner verify --print-certs`, computes the signature checksum, and uploads to the release:

- `NovrinKids-Android-<tag>.apk`
- `provisioning-<tag>.json`: the QR payload above with `"novrin.enrol_code": "ENROL_CODE"`
- `SHA256SUMS-android.txt`: SHA-256 of the two files above

The `android` CI workflow repeats this path on every change with a throwaway key, so the signing config and scripts stay working before the real key exists.

### Automatic updates

A protected phone updates Novrin Kids by itself. Once a day, and once after each restart or enrolment, it asks GitHub for the latest published release (drafts and prereleases are ignored), **only on Wi-Fi or another unmetered network, never on mobile data**. If the release tag (`vMAJOR.MINOR.PATCH`) is newer than the installed version, it downloads `NovrinKids-Android-<tag>.apk`, checks its SHA-256 against `SHA256SUMS-android.txt` from the same release, and installs it silently; on a mismatch nothing is installed. Android itself refuses an APK signed with any key other than the release key, or with a lower version. Only a phone where Novrin Kids is **Device Owner** updates itself; anywhere else it does nothing. The "App installs blocked" protection is lifted for the few seconds of the install and put back afterwards. The release workflow sets each APK's `versionName`/`versionCode` from the tag (`scripts/android-version.sh`: `v1.2.3` gives `1.2.3` / `10203`), so every release installs as an upgrade. The outcome is logged under the `NovrinUpdate` tag (`adb logcat -s NovrinUpdate`).

### Getting the setup QR text from a release

```sh
gh release download <tag> --repo efunnuga-bamidele/novrin-kids --pattern 'provisioning-*.json' --pattern SHA256SUMS-android.txt
sha256sum -c --ignore-missing SHA256SUMS-android.txt
node scripts/make-qr-payload.mjs provisioning-<tag>.json <8-digit-code>
```

The checksum in the JSON must match the one `make-android-keystore.sh` printed for the release key. `make-qr-payload.mjs` (Node 22, no dependencies, works offline) checks the code is exactly 8 digits with no spaces, fills it in, and prints the QR text as one line of JSON. `node scripts/make-qr-payload.mjs --self-test` runs its built-in checks.

Novrin Parent does the same in `apps/parent/lib/qr-payload.ts` (stricter: exact keys, component name and this repository's release download URL), fetching the latest release's JSON server-side (cached for an hour) and drawing the QR code in the browser. The script is for setup without Novrin Parent. **Never paste the output into a QR website**: it holds the live setup code. Render it with an offline tool on your own computer (for example `qrencode -t ansiutf8`), at setup time, and do not save the output.

### Setup on the phone (no laptop)

Android 11 and newer, phone already in use, nothing erased. The same rules as the USB route below apply (no
accounts, one user, no other device owner); the app walks through them itself over **Wireless debugging**.

1. Install Novrin Kids from the release APK and open it. Under **Set up this phone**, tap **Start the setup steps**.
2. Follow the checklist top to bottom. Each step ticks itself once done; **Refresh** re-checks everything:
   - *Android 11 or newer*: Android 10 phones are told to use the laptop route.
   - *Xiaomi, Redmi, POCO only*: **Install via USB** and **USB debugging (Security settings)** on, ticked by hand
     (they cannot be read), and done before the Mi account is signed out.
   - *Developer options* (read from `Settings.Global.DEVELOPMENT_SETTINGS_ENABLED`).
   - *Wireless debugging*: pair with the 6-digit code from **Pair device with pairing code**.
   - *Sign out of every account*: lists each account (Google, WhatsApp, Mi account, Facebook, else the type) with
     an **Open** button. The first list read is saved (type and name only, in the app's encrypted store) for the
     sign-back-in step.
   - *Only one user*.
   - **Make Novrin the phone manager**: enabled only when every step above is done; runs `set-device-owner` over
     the connection, then forgets the connection and starts the 1-hour **setup mode** (as after enrolment).
   - *Sign accounts back in*: the saved list with a tick per account as it reappears. The list is deleted once
     all are back, or when **I'm finished signing in** is tapped.
   - *Link to Novrin Parent*: the usual setup-code entry.
3. Switch Wireless debugging off afterwards (setup mode's end blocks debugging anyway).

The checklist card disappears once Novrin is Device Owner and no accounts wait to be signed back in. If any step
will not go through, use the USB route below.

### No-wipe setup: USB and adb

Use this for a phone already in use: **nothing on the phone is erased**. Android only needs, at the moment the command runs:

- **no accounts signed in**: none in Settings → Accounts (Google, Mi account, and apps that add an account there, such as WhatsApp, Telegram or Facebook). Removing an account there does not delete the app or, for WhatsApp, its chats; but back up WhatsApp chats first anyway, and note photos synced only to Google Photos stay in the cloud.
- **only one user**: turn off Second space, Dual apps / App twin and any guest or other user.
- **no other device owner**: an old Aevora Kids that was set up by QR code cannot be replaced without a wipe.

1. Enable Developer options (tap Build number 7 times) and turn on **USB debugging** (Xiaomi: also **Install via USB** and **USB debugging (Security settings)**; these need the Mi account signed in, so turn them on first, then remove the Mi account).
2. Remove every account and extra user as above.
3. Connect by USB to a computer with adb, accept the debugging prompt, and install the APK: `adb install NovrinKids-Android-<tag>.apk`
4. Run:

```sh
adb shell dpm set-device-owner org.novrin.kids/.admin.NovrinAdminReceiver
```

It prints `Success: Device owner set`. An error naming accounts or users means one is still there (`adb shell dumpsys account` lists them).

5. Open Novrin Kids and use **Enter setup code** with a code from Novrin Parent (Add a device). The protections apply straight away, the same as a QR setup.
6. The phone is now in **setup mode** for 1 hour from when the code was entered: adding accounts and USB debugging are allowed. Sign the accounts back in during that hour, then turn USB debugging off. After the hour both are blocked again; to sign in an account later, open the phone in Novrin Parent (Devices) and tap **Allow for 1 hour** under Setup mode (**End setup mode** stops it early).

### Device notes

- **Xiaomi (MIUI / HyperOS):** the no-wipe setup needs **Install via USB** and **USB debugging (Security settings)** turned on in Developer options. These require a signed-in Mi account; turn them on, then remove the Mi account before `set-device-owner`.
- **Infinix (XOS):** turn battery optimisation off for Novrin Kids. The app requests this itself.
- Android 10 (Infinix) and 13/14 (Xiaomi) both support QR provisioning through the 6-tap welcome-screen gesture.

### Status

- Release signing with a fixed key from CI secrets: done (see Release signing). It needs the owner to create the key and set the four secrets once; until then the release workflow stops with a "secrets missing" error. CI debug builds use a new key per run and cannot match a fixed `SIGNATURE_CHECKSUM`.
- QR rendering in Novrin Parent: not done. `scripts/make-qr-payload.mjs` produces the QR text only.
