# Aevora Kids: setup guide

For the parent at home. Do one device at a time. Keep your own phone with you: it shows the setup codes.

Allow about **20 minutes per phone** and **15 minutes per laptop**. You need good internet (Wi-Fi) for each one.
If data is short, download the laptop file once and copy it to the other laptop with a USB stick.

---

## 1. On your own phone: open Aevora Parent (once)

1. Open **https://aevora-parent.vercel.app** in your phone's browser.
2. Type your email address and tap **Send me a sign-in link**. Open the email and tap the link.
3. The first time, give your family a name and your name. Then add each child: name, class and subjects.
4. Put it on your home screen: in Chrome tap the **⋮** menu, then **Install app** (on some phones it says
   **Add to Home screen**). A green **A** icon called **Aevora** appears; open it from there, like any app.

If someone else (for example the other parent) set up the family already, ask them to add you instead of making
a new family.

### Aevora Parent on an Android tablet or phone

If your browser has no **Install app** button (this happens on some tablets), install the Aevora Parent app instead:

1. On the tablet or phone, open **https://github.com/efunnuga-bamidele/aevora-kids/releases/latest** in the browser.
2. Under **Assets**, tap **AevoraParent-Android-…apk** (the numbers after "Android-" are the version) to download it.
3. Open the downloaded file. If Android says the browser is not allowed to install apps, tap **Settings**, turn on
   **Allow from this source** (also called **Install unknown apps**), then go back and tap **Install**.
4. Open **Aevora Parent** (the green **A** icon). Type your email address and tap **Send me a sign-in link**.
5. Open the email on the same tablet or phone and tap the link. Aevora Parent opens, and you are signed in.

---

## 2. A child's Android phone

**Read this first:** the phone must be **reset to factory settings**. This **erases everything on it**. Before you
start, back up the child's photos and contacts (for example to Google Photos / Google Contacts), and know the
phone's Google account password.

1. Charge the phone to at least half and connect it to Wi-Fi.
2. Reset it: **Settings → System (or "About phone") → Reset → Erase all data (factory reset)**.
3. When it restarts at the **Welcome / Hello** screen, **tap the same spot on the screen 6 times** quickly.
   A QR-code scanner opens. If it asks, connect to Wi-Fi.
4. On **your** phone, in Aevora Parent: **Devices → Add a device →** choose the child **→ Android phone or tablet**. A QR code and an
   8-digit code appear. They work **once** and for **30 minutes**.
5. Scan the QR code with the child's phone. The phone downloads Aevora Kids and sets itself up. Follow its screens.
6. When it is done, Aevora Kids opens. In Aevora Parent, the phone appears under **Devices** within a few minutes.

If the phone says it has no internet during setup: finish setup, open **Aevora Kids**, type the 8-digit code under
**Enter setup code** (get a new code in Aevora Parent if 30 minutes have passed) and tap **Set up**.

Do **not** take or send a photo of the QR code.

---

## 3. A child's Windows laptop

1. Sign in to the laptop with **your** account (the administrator account the children do not know the password of).
2. Make sure the child has their **own Windows account** as a **Standard User**. If not: **Settings → Accounts →
   Other users → Add account → "I don't have this person's sign-in information" → "Add a user without a Microsoft
   account"**. Choose the name (for example `tobi`) and a password.
3. Download **AevoraKids-Windows-…zip** from
   **https://github.com/efunnuga-bamidele/aevora-kids/releases/latest** (about 90 MB).
4. Right-click the zip → **Extract All…** → **Extract** (into Downloads).
5. Click **Start**, type **PowerShell**, right-click **Windows PowerShell** → **Run as administrator** → **Yes**.
6. Type this and press Enter (change the folder name to match the zip):

   ```powershell
   cd "$env:USERPROFILE\Downloads\AevoraKids-Windows-v0.1.0"
   ```

7. On **your** phone, in Aevora Parent: **Devices → Add a device →** choose the child **→ Windows laptop or PC**. Note the 8-digit code.
8. Type this line, with the child's account name and the code, and press Enter:

   ```powershell
   powershell -ExecutionPolicy Bypass -File .\Install-AevoraKids.ps1 -ChildUser tobi -EnrolCode "1234 5678"
   ```

9. Wait for **Aevora Kids is installed.** The laptop appears under **Devices** in Aevora Parent within a few minutes.

If a red message appears, it says what to do. The common ones: a wrong or expired code (get a new one and run the
line again) and no internet (connect and run the line again; the code is not used up).

---

## 4. Check it works

In Aevora Parent, open the device and try **Lock**, then **Unlock**. The phone or laptop should react within a
minute on Wi-Fi (up to 15 minutes on mobile data).

## 5. Keep these safe

- **Offline unlock code:** if a device has no internet, Aevora Parent → the device → **Offline unlock code → Show code** gives a 6-digit code
  that changes every 30 seconds. Type it on the device.
- **SMS commands:** Aevora Parent → the device → **SMS code** shows the exact text message to send from your phone
  (your number must be saved under **Settings → Parent numbers** first).
- Never give the children your laptop password, your email, or the codes.

---

More detail: [Android phones](ANDROID_PROVISIONING.md) · [Windows laptops](WINDOWS_INSTALL.md)
