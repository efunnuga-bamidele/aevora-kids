# Setting up a child's Android phone with Aevora Kids

Aevora Kids runs as the phone's **Device Owner**. This is what lets it hold the parental controls firmly. Android only allows this on a phone that has just been factory reset, so setup means wiping the phone once.

Tested targets: Infinix Note 8 (Android 10) and Xiaomi Redmi 13C (Android 13/14).

> **Not ready yet.** Release signing (a fixed signing key) is still to come. CI debug builds use a fresh key on every run, so they **cannot** be used for QR setup yet. Until a signed release exists on GitHub Releases, use the USB fallback below.

---

## Part 1: For parents

### Before you start

- You need the phone, its charger, and Wi-Fi you can join (name and password).
- **Back up the phone first** (photos, contacts, chats). Setup erases everything.
- Remove any Google account from the phone before you reset it. If one is on the phone when the reset is done, Android will ask for that account's sign-in afterwards.
- Open **Aevora Parent** on your own phone and keep it ready. It shows the setup QR code.

### Steps

1. Back up the phone.
2. Factory reset it (Settings, then System or Additional settings, then Reset or Erase all data).
3. When the phone restarts at the **Welcome** screen, tap the same spot on the screen **6 times**. A QR scanner opens. (If asked, allow the camera or connect to Wi-Fi first.)
4. Connect to Wi-Fi if the phone asks.
5. In Aevora Parent, show the setup QR code. Scan it with the child's phone.
6. Wait while the phone downloads and installs Aevora Kids. Do not turn it off. This can take a few minutes.
7. When the phone shows the Aevora Kids screen, you are done.

### Important warnings

- **The QR code contains a one-time setup code** (8 digits, valid 30 minutes, works once). It holds no secrets, but until it is used anyone with it could link their phone in place of your child's. Show it only at the moment of setup and do not share a photo of it.
- **If setup had no internet**, open Aevora Kids on the child's phone: under **Enter setup code**, type the 8-digit code shown in Aevora Parent (Devices, Add device) and tap **Set up**. The box disappears once the phone is linked.
- **Infinix (XOS):** battery saving can stop Aevora in the background. Aevora will ask to be excluded from battery optimisation. Say yes. If you skipped it: Settings, Battery, App battery management, Aevora Kids, No restrictions.
- **Xiaomi (MIUI / HyperOS):** the USB method may need extra switches, see the technical section.

### If the phone says "settings unreadable"

Very rarely the phone's secure storage can fail. Aevora then ignores every SMS command, so the phone can no longer be unlocked remotely, and the normal factory reset is blocked on purpose. The only way out is a **recovery-mode wipe**: switch the phone off, then hold Power + Volume Up until the recovery menu appears (Infinix and Xiaomi both use this), choose "Wipe data / factory reset", then set the phone up again with a new QR code. Everything on the phone is erased, so keep photos backed up.

### Phones set up with an older Aevora Kids build

Phones set up before the setup-code change (when the QR code itself carried the secrets) show "already set up" but never sync with Aevora Parent: they have no device account, and Aevora never enrols a phone twice. Factory reset such a phone and set it up again with a new QR code (Part 1). Back up photos first.

### If the QR code does not work

Use the USB method (technical section below) or ask whoever set up the app for you.

---

## Part 2: Technical

### Identifiers

- Package: `org.aevora.kids`
- Admin component: `org.aevora.kids/.admin.AevoraAdminReceiver`
- APK source: a GitHub Release of `efunnuga-bamidele/aevora-kids`

### Admin extras (first-run settings)

Read by `apps/android/app/src/main/kotlin/org/aevora/kids/admin/Enrolment.kt` from the extras bundle. Only one key, a string. It is used once: if the phone is already enrolled (holds a HOTP secret) or its store cannot be read, it is ignored (re-enrolment needs a factory reset). Secrets and parent numbers are **not** read from the QR any more; they come from the enrolment response (`docs/specs/DEVICE_SYNC.md` section 1).

| Key | Value |
|---|---|
| `aevora.enrol_code` | The 8-digit one-time code from `create_enrolment_code` (spaces allowed, e.g. `1234 5678`). Kept in the encrypted store; the sync worker redeems it at `functions/v1/enrol-device` as soon as there is a network, retrying while offline. A rejected code (`bad_code`) is dropped and the status screen offers **Enter setup code** |

### QR code payload

A JSON object. Every key is `android.app.extra.` plus the name below:

| Field | Value |
|---|---|
| `PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME` | `org.aevora.kids/.admin.AevoraAdminReceiver` |
| `PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION` | HTTPS URL of the release APK, e.g. `https://github.com/efunnuga-bamidele/aevora-kids/releases/download/<tag>/<apk-file>` |
| `PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM` | URL-safe base64 of the SHA-256 of the APK signing certificate (see below) |
| `PROVISIONING_WIFI_SSID` | Wi-Fi name |
| `PROVISIONING_WIFI_PASSWORD` | Wi-Fi password |
| `PROVISIONING_WIFI_SECURITY_TYPE` | `WPA`, `WEP` or `NONE` |
| `PROVISIONING_SKIP_ENCRYPTION` | `true` or `false` |
| `PROVISIONING_ADMIN_EXTRAS_BUNDLE` | Object holding the `aevora.enrol_code` key above |

Example (placeholders only, never commit real values):

```json
{
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": "org.aevora.kids/.admin.AevoraAdminReceiver",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": "https://github.com/efunnuga-bamidele/aevora-kids/releases/download/<tag>/<apk-file>",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM": "<url-safe-base64-sha256>",
  "android.app.extra.PROVISIONING_WIFI_SSID": "<ssid>",
  "android.app.extra.PROVISIONING_WIFI_PASSWORD": "<wifi-password>",
  "android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE": "WPA",
  "android.app.extra.PROVISIONING_SKIP_ENCRYPTION": true,
  "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE": {
    "aevora.enrol_code": "<8 digits>"
  }
}
```

Render this JSON as a QR code only on the parent's screen at setup time, and do not log or persist it.

### Computing the signature checksum

The checksum is of the **signing certificate**, not the APK file. With the Android build tools:

```sh
apksigner verify --print-certs app-release.apk
# look for: Signer #1 certificate SHA-256 digest: <hex>

# convert that hex to URL-safe base64 (padding removed):
echo '<hex>' | xxd -r -p | base64 | tr '+/' '-_' | tr -d '='
```

Or straight from the keystore:

```sh
keytool -exportcert -alias <alias> -keystore <keystore> \
  | openssl dgst -sha256 -binary | openssl base64 | tr '+/' '-_' | tr -d '='
```

The value must come from the fixed release key. If the key changes, every QR code must be regenerated.

### Fallback: USB and adb

Requires **no Google account (and no other accounts) on the phone**, or `set-device-owner` is refused.

1. Factory reset the phone. Skip account sign-in during setup.
2. Enable Developer options (tap Build number 7 times) and turn on USB debugging.
3. Connect by USB, accept the debugging prompt, and install the APK: `adb install app-release.apk`
4. Run:

```sh
adb shell dpm set-device-owner org.aevora.kids/.admin.AevoraAdminReceiver
```

The admin extras are not applied by this route. Open Aevora Kids and use **Enter setup code** with a code from Aevora Parent.

### Device notes

- **Xiaomi (MIUI / HyperOS):** the adb fallback may need **Install via USB** and **USB debugging (Security settings)** turned on in Developer options. These can require signing into a Mi account. Sign in to the Mi account only for setup; a Google account must still be absent.
- **Infinix (XOS):** turn battery optimisation off for Aevora Kids. The app requests this itself.
- Android 10 (Infinix) and 13/14 (Xiaomi) both support QR provisioning through the 6-tap welcome-screen gesture.

### Status

- Release signing with a fixed key from CI secrets: not done. CI debug builds use a new key per run and cannot match a fixed `SIGNATURE_CHECKSUM`.
