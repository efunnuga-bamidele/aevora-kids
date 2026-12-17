# Novrin Parent — native Android app

Decision (2026-12-14, owner): Novrin Parent on Android becomes a fully native app. The website
(apps/parent) stays for computers and keeps every feature; both talk to the same Supabase project,
under the same row-level security, so neither needs the other.

## Principles
- **Same package, same key.** `org.novrin.parent`, signed with the existing release key, so it installs
  over today's APK (which only shows the website) and keeps self-updating from GitHub releases.
- **No server of our own.** Sign-in is Supabase Auth email code (`/auth/v1/otp`, `/auth/v1/verify`), data is
  PostgREST (`/rest/v1/...`) and the existing RPCs with the parent's own session. Command signing uses the
  shared Kotlin rules module (`apps/android/rules`, the same code the phones verify with), reading
  `device_secret.command_key` the parent may already read. SHARED_RULES and DEVICE_SYNC stay the contract.
- **Parity with the website**, screen by screen (list below). A feature is not "done" on native until it
  behaves like the website for the same data.
- **Pick, don't type.** Apps are chosen from the child's reported app list (`device_app`); typing a package
  name is only a fallback for apps not installed yet.
- **Works on weak connections.** Last-loaded data is cached on the phone and shown with its age; writes
  show clear success / failure; nothing is lost silently.
- **Secrets.** The session lives in app-private storage encrypted with an Android Keystore key, never
  logged, excluded from backup. Command keys are read when needed and never stored.

## Look and feel
Material 3, Jetpack Compose. Brand: green #12724a, yellow #f5c542, the house-and-star mark. Bottom
navigation: Home · Children · Devices · Requests · More. Cards, large touch targets, plain words for a
non-technical parent, light and dark themes.

## Stages
1. **Foundation:** app skeleton, theme, navigation, sign-in with email code, session refresh, cached
   repository layer, Home (children and their devices with online/battery/protected status), self-update
   kept, sign-out. Replaces the web shell.
2. **Devices:** device list, device page (status, Lock / Unlock / Bedtime / Bonus / Data on-off-add /
   Locate with map link / Setup mode / Remove Novrin, command history with status), add a device and its
   8-digit setup code, delete never-set-up devices, offline unlock code (TOTP), SMS command composer
   (HOTP code + opens the SMS app).
3. **Rules:** Children (add / edit), Schedule and apps, Phone controls, Data limits (with usage), all
   with app pickers.
4. **The rest:** Requests (approve / deny), Settings (parent numbers, SMS permissions), Curriculum (read),
   background check for new requests with a notification.
5. **Parity review and release:** screen-by-screen comparison with the website, fresh code review,
   release.

## Requests: approving an install
- Approving an `install_app` request sends a signed `approve_install` command (`app_name` from `detail.app_name`,
  `minutes` 60, `package` only when `detail.package` is a valid Android package name, plus `expires_at`) to the child's
  active **Android** phones only; a Windows device would refuse the unknown kind, and the app will not sign one for it.
  The name is cleaned as the website does (`Requests.appName`: control characters become spaces, trimmed, clipped to 100 UTF-16 units without splitting a surrogate pair), so both apps send in the same cases. A request whose cleaned name is blank is approved with nothing sent, and the parent reads "Approved, but there was nothing to send to the phone."
- With no active Android phone the approval is still recorded and the parent reads "Approved, but there is no phone to
  send it to: this child has no Android phone set up with Novrin."
- A phone that cannot be reached puts the request back to waiting, as for extra time (`detail.sent_to` keeps the phones
  that got it). The payload is checked in tests with the phone's own verifier (`apps/android/rules` `Commands.verify`);
  `approve_install` is in `shared/test-vectors/commands.json` (sign case 9, and verify vectors); the Windows tests skip it because Windows laptops never receive the kind.

## Adding a device (linking)
- **Back navigation.** "Add a device" opened from a child's page returns to that child's page, whether the parent
  cancels, or opens the new device and goes back from it. Opened from the Devices tab, back stays on Devices.
  Choosing any tab forgets where Add was opened from. (`AddDeviceNav`, unit-tested.)
- **Re-using a waiting device.** Add a device first looks for the newest device of that child and type that is still
  waiting to be set up (pending, no account yet) and gives it a fresh code (`renew_enrolment_code`) instead of piling up
  devices. So a second "Add a device" for the same child and type replaces the earlier code, which stops working. If
  that device was linked in the meantime, a new device and code are made (`create_enrolment_code`).
- **The code screen** has three states: *live* (the code with "Works until HH:MM (expires in N min). Use it once."),
  *expired* ("Expired - get a new code.") and *linked* ("Done - this device is linked", once the device has used
  the code). The code card is the first thing on the device page.
- **A waiting device's actions** (on its line in a list and on its page): "Get a new code" (replaces the old code) and
  "Cancel" (deletes the never-set-up device; the server also checks it is still pending).
- **Plain errors.** Raw server text is never shown. Known refusals are mapped to plain sentences telling what to do
  (device already linked or removed, child not on this account, device no longer on this account, choose Android or
  Windows, account not allowed - sign out and in); anything else gets the action's own "please try again" sentence.
- **Windows account name** in the installer line follows the website: first word of the child's name, accents made
  plain, lowercase, letters and digits only, at most 20 characters, else `child`
  (`shared/test-vectors/windows-user-name.json`, checked by both apps' tests).
