# Setting up a phone from another country

Use this when the child's phone is already in use (so it can't be wiped) and the parent who sets it up is far
away. The phone is plugged into the child's Windows laptop at home. The parent controls the laptop over the
internet with RustDesk, and a script on the laptop shows the phone's screen there and does the technical part.
The person at home only does the few taps in Part 1, on a video call.

Nothing on the phone is erased. For the rules behind it, see "No-wipe setup" in
[ANDROID_PROVISIONING.md](ANDROID_PROVISIONING.md#no-wipe-setup-usb-and-adb).

**Before you start, know this:** for a few minutes the phone must have **no accounts** on it (Google, Mi account,
WhatsApp and so on). Removing an account does not delete apps, photos or chats. Once the 8-digit setup code is
entered, Novrin Kids has a 60-minute **setup mode** in which accounts can be added again and USB debugging stays
on, so you sign everything back in during that hour. After it, both are blocked automatically. If you run out of
time, a parent can restart it: Novrin Parent, device page, **Setup mode**, **Allow for 1 hour**.

## Easiest: set up on the phone, no laptop (Android 11 or newer)

If the phone has Android 11 or newer, mum can do it on the phone alone, with dad on a video call if she likes.
Nothing is erased. You need the phone on Wi-Fi and Novrin Kids installed on it.

1. Open **Novrin Kids** and tap **Start the setup steps** (under "Set up this phone").
2. Do the steps from top to bottom. Each one has one button that takes you to the right place in Settings.
   Come back to Novrin after each one; it ticks the step by itself. Tap **Refresh** if it hasn't.
3. **Xiaomi, Redmi or POCO:** do the Xiaomi step first, while the Mi account is still signed in (see A below for
   where the two switches are), then tick **I have turned both on**.
4. **Wireless debugging:** in Developer options turn on **Wireless debugging**, tap its name, then tap **Pair
   device with pairing code**. Keep the code showing (Settings and Novrin side by side) and type the 6 numbers into
   Novrin.
5. **Sign out of every account:** Novrin lists them (Google, WhatsApp, Mi account ...) and remembers the list.
   Back up WhatsApp first. Signing out does not delete apps, photos or chats.
6. Tap the big **Make Novrin the phone manager** button. If something is still in the way, Novrin says what to fix.
7. **Sign accounts back in** within the hour: Novrin ticks each one as it comes back.
8. **Link to Novrin Parent:** type the 8-digit code from Novrin Parent.

Android 10, or stuck on a step? Use the laptop route below.

## Part 1: For mum (at home, with the phone and the laptop)

You need: the phone, the laptop, the phone's charging cable (the one that came with the phone), and a video call
with the children's dad on another phone.

### A. Turn on USB debugging on the phone

**Xiaomi, Redmi or POCO (MIUI or HyperOS)**

The Mi account must still be signed in, and a SIM card must be in the phone, for steps 5 and 6.

1. Open **Settings**, then **About phone**.
2. Tap **MIUI version** (on HyperOS: **OS version**) 7 times quickly. Type the screen lock if asked. It says
   "You are now a developer".
3. Go back to **Settings**, then **Additional settings**, then **Developer options**.
4. Turn on **USB debugging**, then tap **OK**.
5. Turn on **Install via USB**. Wait for the countdown and tap through the warnings (**Next**, then **Accept**).
6. Turn on **USB debugging (Security settings)**. Wait for the countdown and tap through the warnings the same way.

**Infinix (XOS)**

1. Open **Settings**, then **About phone**.
2. Tap **Build number** 7 times quickly. Type the screen lock if asked. It says "You are now a developer".
3. Go back to **Settings**, then **System**, then **Developer options**. (Can't find it? Type
   `Developer options` in the search box at the top of Settings.)
4. Turn on **USB debugging**, then tap **OK**.

### B. Plug the phone into the laptop

1. Plug the phone into the laptop with the phone's own cable.
2. If the phone asks what to use USB for, tap **File transfer**.
3. The phone shows **Allow USB debugging?** Tick **Always allow from this computer**, then tap **Allow**.
   (If nothing appears, unplug the cable and plug it in again.)

### C. Let dad onto the laptop

1. On the laptop, open **RustDesk** (Start menu, or the icon on the desktop). If it isn't there, open
   **rustdesk.com** in the browser, click **Download**, choose the Windows version and open the file you
   downloaded.
2. On the left, under **Your Desktop**, read out the **ID** (9 or 10 digits) and the **One-time Password**.
3. When a box asks whether to accept the connection, click **Accept**.
4. Leave the phone plugged in and the laptop on charge. Dad may ask you to tap something on the phone.

## Part 2: For the parent

### Connect

1. Install RustDesk on your computer (rustdesk.com) or on your phone (Play Store or App Store: "RustDesk Remote
   Desktop"). A computer is much easier.
2. Type the ID mum reads out, click **Connect**, then type the one-time password.

### Run the script on the laptop

1. On the laptop, open **Start**, type `PowerShell` and open **Windows PowerShell** (not as administrator).
2. Paste this line and press Enter (RustDesk passes your clipboard through):

```powershell
[Net.ServicePointManager]::SecurityProtocol = 'Tls12'; iwr -UseBasicParsing https://raw.githubusercontent.com/efunnuga-bamidele/novrin-kids/main/scripts/windows/Setup-ChildPhone.ps1 -OutFile $env:TEMP\Setup-ChildPhone.ps1; powershell -NoProfile -ExecutionPolicy Bypass -File $env:TEMP\Setup-ChildPhone.ps1
```

The script is [scripts/windows/Setup-ChildPhone.ps1](../scripts/windows/Setup-ChildPhone.ps1). It needs no
administrator rights. Add `-ReleaseTag v0.2.0` at the end to install a particular release instead of the latest.

### What you will see

Each step prints a line like `[3/9] Waiting for the phone ...`:

1. **Getting the phone tools**: downloads scrcpy (about 12 MB; it includes adb) and checks its fingerprint.
2. **Getting the Novrin Kids app**: downloads the app (about 26 MB) from the latest release and checks it against
   the release's SHA256SUMS-android.txt.
3. **Waiting for the phone**: tells you what is wrong until exactly one phone is connected and allowed.
4. **Opening the phone's screen**: a window "Child phone - Novrin setup" shows the phone; click and type in it to
   use the phone. A black log window opens with it; leave it.
5. **Checking for a Device Owner**: if Novrin Kids already is one, it skips to step 9. If another app is, it
   stops: only a factory reset can change that.
6. **Installing Novrin Kids**: if the phone asks, tap **Install**.
7. **Removing the accounts and extra users**: lists each account (Google, Mi account, WhatsApp, ...) and extra user
   (Second space, Dual apps, Guest). Remove them in the phone window: **Settings > Accounts** (Xiaomi: **Accounts
   & sync**), tap the account, **Remove account**. Back up WhatsApp first (**WhatsApp > Settings > Chats > Chat
   backup**). Delete Second space and turn Dual apps off for every app. Press Enter to check again.
8. **Making Novrin Kids the Device Owner**: prints `Novrin Kids is now the Device Owner.` or what went wrong.
   The phone window stays open afterwards. (If the connection drops during this step the script checks the phone
   and tells you; if the phone window closed, run the script again.)
9. **Opening Novrin Kids**: then lists what is left:
   - In Novrin Parent, open the child's page and tap **Add <name>'s phone or laptop** to get an 8-digit code.
   - On the phone, in Novrin Kids, tap **Enter setup code** and type it in the phone window (or have mum type it).
     Setup mode starts and lasts 60 minutes.
   - Within the hour, sign the accounts back in: WhatsApp and Telegram from inside their apps, Google and Mi
     accounts in **Settings > Accounts**.
   - Turn USB debugging off (or let setup mode end, which blocks it), unplug the phone, and check it appears in
     Novrin Parent.
   - Out of time? Novrin Parent, device page, **Setup mode**, **Allow for 1 hour**.

If the script stops, fix what it says and run the same line again: it reuses what it already downloaded and checked.

### Troubleshooting

- **"No phone found yet" for ever:** the cable may be charge-only. Use the cable that came with the phone, or
  another one that can transfer files. Also check USB debugging is still on.
- **Xiaomi won't turn on "Install via USB" or "USB debugging (Security settings)":** both need the Mi account
  signed in and a SIM card in the phone (mobile data may need to be on for the first time). Turn them on
  before removing the Mi account. Without the security setting, the phone window shows the screen but clicks
  don't work, and the Device Owner step fails with a SecurityException.
- **An account keeps coming back:** the app it belongs to signs itself in again. Don't open that app during
  setup; force-stop it (**Settings > Apps > the app > Force stop**) and remove the account again, then press
  Enter straight away. Never use "Clear data" on WhatsApp: that deletes the chats.
- **An account you can't find in Settings:** the script names its type. Sign out inside that app, or, after a
  backup, uninstall the app for the moment and reinstall it later.
- **Data use:** the downloads are about 40 MB in total. RustDesk sends the laptop's screen to you for the whole
  session, which can use a few hundred MB an hour; on mobile data, lower the quality in RustDesk's toolbar and
  close the session as soon as you are done.
- **"Another app is already in charge of this phone":** for example an old Aevora Kids set up by QR code. Only a
  factory reset clears it; see Part 1 of [ANDROID_PROVISIONING.md](ANDROID_PROVISIONING.md).
