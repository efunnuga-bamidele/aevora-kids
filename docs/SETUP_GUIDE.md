# Novrin Kids: setup guide

For the parent at home. Do one device at a time. Keep your own phone with you: it shows the setup codes.

Allow about **20 minutes per phone** and **15 minutes per laptop**. You need good internet (Wi-Fi) for each one.
If data is short, download the laptop file once and copy it to the other laptop with a USB stick.

---

## 1. On your own phone: open Novrin Parent (once)

1. Open **https://novrin-parent.vercel.app** in your phone's browser.
2. Type your email address and tap **Send me a sign-in link**. Open the email and tap the link, or type the
   6-digit code from the email into Novrin Parent.
3. The first time, give your family a name and your name. Then add each child: name, class and subjects.
4. Put it on your home screen: in Chrome tap the **⋮** menu, then **Install app** (on some phones it says
   **Add to Home screen**). A green **A** icon called **Novrin** appears; open it from there, like any app.

If someone else (for example the other parent) set up the family already, ask them to add you instead of making
a new family.

### Novrin Parent on an Android tablet or phone

If your browser has no **Install app** button (this happens on some tablets), install the Novrin Parent app instead:

1. On the tablet or phone, open **https://github.com/efunnuga-bamidele/novrin-kids/releases/latest** in the browser.
2. Under **Assets**, tap **NovrinParent-Android-…apk** (the numbers after "Android-" are the version) to download it.
3. Open the downloaded file. If Android says the browser is not allowed to install apps, tap **Settings**, turn on
   **Allow from this source** (also called **Install unknown apps**), then go back and tap **Install**.
4. Open **Novrin Parent** (the green **A** icon). Type your email address and tap **Send me a sign-in link**.
5. Open the email on the same tablet or phone and tap the link. Novrin Parent opens, and you are signed in.

### Sign in with a code (one-time change in Supabase)

Novrin Parent can also sign you in with a 6-digit code from the sign-in email. This helps when the link opens in
the wrong browser or app. For the code to appear in the email, change the email text once:

1. Open the Supabase dashboard for the Novrin project, then **Authentication → Emails → Templates → Magic Link**
   (on some versions: **Authentication → Email Templates → Magic Link**).
2. Set **Subject** to: `Your Novrin Parent sign-in code`
3. Replace everything in **Message body** with the text below, then tap **Save**.

```html
<h2>Sign in to Novrin Parent</h2>
<p>Your sign-in code is:</p>
<p style="font-size:28px;font-weight:bold;letter-spacing:6px">{{ .Token }}</p>
<p>Type this code in Novrin Parent. Or tap this link on the phone or computer where you asked for it:</p>
<p><a href="{{ .ConfirmationURL }}">Sign in to Novrin Parent</a></p>
<p>The code and the link work once. If they have stopped working, ask for a new email.</p>
<p>If you did not ask to sign in, ignore this email.</p>
```

4. Do the same in the **Confirm signup** template (it is sent the first time a new email address signs in).
5. Check **Authentication → Sign In / Providers → Email**: **Email OTP Length** must be **6**.

---

## 2. A child's Android phone

**Read this first:** the phone must be **reset to factory settings**. This **erases everything on it**. Before you
start, back up the child's photos and contacts (for example to Google Photos / Google Contacts), and know the
phone's Google account password.

**Phone already in use and you can't wipe it?** There is a way that keeps everything: you briefly sign the
phone out of its accounts, connect it to a computer by USB, and run one command. See "No-wipe setup" in
[ANDROID_PROVISIONING.md](ANDROID_PROVISIONING.md#no-wipe-setup-usb-and-adb).
Setting it up from another country, with the phone plugged into the child's laptop at home? See
[REMOTE_PHONE_SETUP.md](REMOTE_PHONE_SETUP.md).

1. Charge the phone to at least half and connect it to Wi-Fi.
2. Reset it: **Settings → System (or "About phone") → Reset → Erase all data (factory reset)**.
3. When it restarts at the **Welcome / Hello** screen, **tap the same spot on the screen 6 times** quickly.
   A QR-code scanner opens. If it asks, connect to Wi-Fi.
4. On **your** phone, in Novrin Parent: **Devices →** find the child's name **→ Add a device →** (or, right after adding a child, the **Add … phone or laptop** button on their page) **→ Android phone or tablet**. A QR code and an
   8-digit code appear. They work **once** and for **30 minutes**.
5. Scan the QR code with the child's phone. The phone downloads Novrin Kids and sets itself up. Follow its screens.
6. When it is done, Novrin Kids opens. In Novrin Parent, the phone appears under **Devices** within a few minutes.

If the phone says it has no internet during setup: finish setup, open **Novrin Kids**, type the 8-digit code under
**Enter setup code** (get a new code in Novrin Parent if 30 minutes have passed) and tap **Set up**.

**Novrin Kids already on the phone** (for example after the no-wipe setup)? You only need the code: open
**Novrin Kids** on the phone, tap **Enter setup code**, type the 8 digits and tap **Set up**. On the website the code
screen says **Done — this device is linked** as soon as the phone has used it.

Asked for a code twice? That is fine: if the child already has a phone (or laptop) **waiting to be set up**, it gets
the new code instead of a second entry being added, and the older code stops working. A device that is waiting shows
**Get a new code** and **Cancel** (cancel removes it; nothing changes on any phone or laptop).

Do **not** take or send a photo of the QR code.

---

**Ask to install.** Your child can ask for a new app from the Novrin Kids screen ("Ask to install an app"). The
ask shows in Novrin Parent under Requests. If you approve, the phone lets your child install ONE new app of any kind
within the next hour, not only the app they asked for (apps you have banned stay hidden). The window closes after the
first new app, or after 60 minutes, and then installs are blocked again. Asking works once the phone is linked to Novrin Parent.

## 3. A child's Windows laptop

1. Sign in to the laptop with **your** account (the administrator account the children do not know the password of).
2. Make sure the child has their **own Windows account** as a **Standard User**. If not: **Settings → Accounts →
   Other users → Add account → "I don't have this person's sign-in information" → "Add a user without a Microsoft
   account"**. Choose the name (for example `tobi`) and a password.
3. Download **NovrinKids-Windows-…zip** from
   **https://github.com/efunnuga-bamidele/novrin-kids/releases/latest** (about 90 MB).
4. Right-click the zip → **Extract All…** → **Extract** (into Downloads).
5. Click **Start**, type **PowerShell**, right-click **Windows PowerShell** → **Run as administrator** → **Yes**.
6. Type this and press Enter (change the folder name to match the zip):

   ```powershell
   cd "$env:USERPROFILE\Downloads\NovrinKids-Windows-v0.1.0"
   ```

7. On **your** phone, in Novrin Parent: **Devices →** find the child's name **→ Add a device →** (or, right after adding a child, the **Add … phone or laptop** button on their page) **→ Windows laptop or PC**. Note the 8-digit code. On the website, the code screen shows the whole line below with
   the code already filled in, and a **Copy** button.
8. Type this line, with the child's account name and the code, and press Enter:

   ```powershell
   powershell -ExecutionPolicy Bypass -File .\Install-NovrinKids.ps1 -ChildUser tobi -EnrolCode "1234 5678"
   ```

9. Wait for **Novrin Kids is installed.** The laptop appears under **Devices** in Novrin Parent within a few minutes.

If a red message appears, it says what to do. The common ones: a wrong or expired code (get a new one and run the
line again) and no internet (connect and run the line again; the code still works for 30 minutes from when it was made).

---

## 4. Check it works

In Novrin Parent, open the device and try **Lock**, then **Unlock**. The phone or laptop should react within a
minute on Wi-Fi (up to 15 minutes on mobile data).

## 5. Keep these safe

- **Offline unlock code:** if a device has no internet, Novrin Parent → the device → **Offline unlock code → Show code** gives a 6-digit code
  that changes every 30 seconds. Type it on the device.
- **SMS commands:** Novrin Parent → the device → **SMS code** shows the exact text message to send from your phone
  (your number must be saved under **Settings → Parent numbers** first).
- Never give the children your laptop password, your email, or the codes.

---

More detail: [Android phones](ANDROID_PROVISIONING.md) · [Windows laptops](WINDOWS_INSTALL.md)
