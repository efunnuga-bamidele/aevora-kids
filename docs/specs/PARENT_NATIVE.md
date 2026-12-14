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
