# Changelog

All notable changes to Novrin. Versions follow the release tags (`vX.Y.Z`).

## v0.4.0 (unreleased)

### Linking a device
- Website and Novrin Parent: "Add a device" reuses a device that is still waiting and renews its code. The code is shown as
  `1234 5678` with a countdown, an "Expired" state, "Get a new code", Copy, and a "Linked" state once the device joins.
  Windows shows the one install line to copy.
- Plain-English error messages for every way linking can fail, on the website, in Novrin Parent, on the phone and in
  the Windows installer.
- `enrol-device` edge function: reads everything before acting, survives a lost reply (a retry within 5 minutes gets the
  same device back), counts failed attempts safely, and gives each attempt its own device sign-in. Its rules are unit
  tested in the new `backend` workflow. **Needs deploying once**: `supabase functions deploy enrol-device --no-verify-jwt`.
- Novrin Parent: after "Add a device" from a child's page, Back returns to that child.

### Child's phone (Novrin Kids)
- SMS STATUS reply to a parent's number, rate-limited.
- Tamper alerts by SMS to the parents (wrong codes, bad signatures), queued and retried, old ones dropped, late ones
  say when they happened.
- Mobile-data warning at 80% and when used up, saying when data comes back.
- Ask to install: the child asks for an app; a parent's approval lets the child install one new app within the hour.

### Windows
- Bedtime and parent-lock screen in the child's session; while locked, every program except always-allowed ones is
  closed. Screen readers, the touch keyboard and speech stay available. The parent's account is never locked.
- Tray guardian: the tray is started again if a child ends it; tamper alerts only when it was really closed.
- Self-update from verified GitHub releases (SHA-256 checked), with health check, rollback, and recovery after a
  restart mid-update. Laptops installed before this version need the installer run once more to get it.

### Website
- Commands and Messages pages.
