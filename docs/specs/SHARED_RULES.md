# Shared rules (all apps must match)

The Android child app (Kotlin), the Windows child program (C#) and Novrin Parent (TypeScript) each implement these rules. Each implementation must pass every case in `shared/test-vectors/*.json`. When a rule changes, change this file and the vectors first.

---

## 1. Codes

Two kinds of code, both standard algorithms so every platform has a tested library or a short implementation.

### 1.1 SMS command code — HOTP (RFC 4226)
- Algorithm: HOTP, HMAC-SHA1, **6 digits**.
- Secret: 20 random bytes per device (`device_secret.hotp_secret`), created at enrolment, known to the device and to parents only.
- Counter: the parent app shows the code for `hotp_counter + 1` and increments its counter when the parent sends a command.
- The device accepts a code if it equals HOTP(secret, c) for any `c` in `last_used + 1 … last_used + 20` (look-ahead window 20). On success it sets `last_used = c`. A code at or below `last_used` is rejected, so a code can never be reused.

### 1.2 Offline unlock code — TOTP (RFC 6238)
- Algorithm: TOTP, HMAC-SHA1, **6 digits**, **30-second** step, T0 = 0.
- Secret: 20 random bytes per device (`device_secret.totp_secret`).
- The device accepts the code for the current step and **one step either side** (±30 s) to allow for clock drift.
- After 5 wrong codes in 10 minutes the device refuses codes for 10 minutes and records a tamper event.

### 1.3 SMS command format
```
NOVRIN <COMMAND> [ARGUMENT] <CODE>
```
- Case-insensitive; extra spaces ignored; `<CODE>` is the last token and has exactly 6 digits.
- Commands:

| Command | Argument | Meaning |
|---|---|---|
| `LOCK` | — | Lock the device now |
| `UNLOCK` | — | Unlock the device |
| `BEDTIME` | — | Start bedtime mode now |
| `BONUS` | minutes, 1–240 | Add fun minutes |
| `DATA` | `+N` (MB, 1–2048), `ON` or `OFF` | Add mobile data / allow / stop all mobile data |
| `STATUS` | — | Reply with a status SMS |

- The SMS is ignored entirely (no reply) unless the sender's number is in `parent_number` with `can_send_sms_commands = true`. Numbers are compared after normalising to E.164 Nigerian form: `0803…` → `+234803…`, `234803…` → `+234803…`. After normalising, a parent number must match `^\+\d{8,15}$`; anything containing a letter is rejected (the parent app must refuse such numbers, and the phone ignores senders that don't match).
- Parse results: `ok`, `not_novrin` (first token isn't NOVRIN), `unknown_command`, `bad_argument`, `bad_code_format`.
- **Wrong codes (Android):** after 5 wrong SMS codes in 10 minutes the phone refuses every SMS code, a right one too, for 10 minutes, and texts a tamper alert to every parent number. Anyone who can send an SMS that appears to come from a parent number (a spoofed sender) can keep codes paused this way by sending wrong codes; the alerts stay rate-limited, so it costs at most 10 texts a day.
- **STATUS reply (Android):** one GSM-7 SMS (at most 160 characters of the GSM 03.38 basic set; characters that need the escape table, such as `[ ] { } \ ^ ~ | €`, and anything else are dropped) to the sender only, after a valid code, at most once a minute and 20 times in 24 hours (checked before the phone's state is read); a reply the radio fails to send is not retried (the parent can ask again), e.g. `Novrin: LOCKED. Fun 20 min used, 40 left. Data ON, 35 MB today. Battery 80%. Protected yes. Synced 09:00` (Synced = last cloud rules fetch, Lagos time).
- **Tamper alerts (Android):** plain SMS to every parent number for 5 wrong SMS codes and for a cloud command refused for a bad signature. At most one per kind per hour and 10 per 24 hours, counted when raised. Each alert is queued per parent number and leaves the queue when handed to the radio. One the phone refuses at once (airplane mode, no SIM ready, no permission) stays queued; one the radio later reports as not sent (no signal, radio off) is put back in the queue. The queue is retried at each sync, and the rate limit never applies to a queued alert again, so a failed send does not use it up. The phone never texts any other number.

---

## 2. Earned fun time

Inputs per study session: `active_minutes` (screen on, lesson or quiz in front), `quiz_score` (0–100 or null), plus the child's rule set.

- **Pass mark:** 60. A session earns only if `quiz_score >= 60`.
- **Earned:** `floor(active_minutes × earn_rate)`. Default `earn_rate` = 0.5.
- **Bonuses** (added as separate ledger entries): topic mastered +10; daily plan completed +15 (once per day); 7-day streak +30 (once per streak milestone).
- **Daily cap on spending:** fun minutes **used** per day cannot exceed `daily_cap` (default school day 120, weekend 180). Earning is not capped; spending is.
- **Rollover:** at local midnight, unspent balance above `rollover_cap` (default 60) is removed (ledger entry `kind = spend`, reason `rollover_expired`).
- **Bedtime:** no fun time can be spent during the bedtime mode, whatever the balance.

---

## 3. Mobile data limits

### 3.1 Inputs
- Rules (`data_rule` rows) for one child.
- Usage so far: bytes per app per day, mobile network only (Wi-Fi is not limited unless a `network = 'wifi'` rule exists; Android ignores `network = 'wifi'` rules for now). Week and month totals **include today**. Always-allowed apps are not counted in any total.
- Time windows: `from` is inclusive, `to` is exclusive (16:00–19:00 allows 16:00 up to 18:59).
- The current local date and time (Africa/Lagos).

### 3.2 Always allowed
`novrin` (the child app itself), `whatsapp_approved` (approved-contact WhatsApp), `calls_sms`. They never count against limits and are never blocked.

On Android `whatsapp_approved` is not exempt yet: it needs the approved-contact inbox. Until then WhatsApp is blocked and counted like any app; under strict mode parents allow `com.whatsapp` with a `strict_allow` rule.

### 3.3 Decision for an app at a moment
Evaluate in this order; the first rule that blocks wins:

1. **Data switched off** (`DATA OFF` in force) → block.
2. **Strict mode**: if the app has no `strict_allow` rule → block. Strict mode is on when the child has at least one `strict_allow` rule; with none it is off and steps 1 and 3–6 still apply (Android; Windows does not enforce data limits yet).
3. **Time window:** if any `window` rules exist and now is outside all of them → block.
4. **Per-app limit:** `per_app` rule for this app and today's usage of this app ≥ `limit_mb` → block.
5. **Today's limit:** the day's limit is the first that exists of: `date` rule for today, `weekday` rule for today's weekday (1 = Monday), `daily` rule. If today's total (all counted apps) ≥ that limit → block.
6. **Weekly limit** (Monday–Sunday) and **monthly limit** (calendar month): if total ≥ limit → block.
7. Otherwise **allow**, and report `remaining_mb` = the smallest remaining amount across the limits that apply (null if none apply).

Bonus data (`DATA +N`, or approved "more data" requests) raises **today's** limit by N MB for today only.

### 3.4 Warnings
- `warn_80`: total for today reaches 80% of today's limit (once per day).
- `limit_reached`: a block from steps 4–6 starts (once per rule per period).

Details (Android, `DataWarnings` in `apps/android/rules`; Windows does not warn yet):
- A threshold counts as reached at or above it: 40 of 50 MB is 80%. Today's limit includes today's bonus.
- Periods: today's limit and per-app limits per day, weekly per Monday–Sunday week, monthly per calendar month (Africa/Lagos).
- Once given, a warning is not given again in its period, even if a bonus lifts the limit and the new limit is reached.
- When today's limit is reached, the day's `warn_80` is no longer given: "used up" replaces it.
- A rule with `limit_mb` 0 gives no warning (no data is allowed; nothing was used up), and nothing is given while `DATA OFF` is in force.
- The child sees a notification: "You have used most of today's mobile data (40 of 50 MB). Save the rest for what matters." and, when used up, "Today's mobile data is used up. Novrin, calls and text messages still work, and so does Wi-Fi. Ask a parent for more." (week and month likewise; a per-app limit names the app).

MB means 1,000,000 bytes everywhere.

---

## 4. Schedules, app categories and fun time

### 4.1 Inputs (from `rule_set`, one row per child)
- `modes.slots`: a list of `{kind, days, from, to}`.
  - `kind`: `bedtime` | `quiet` (dinner, siesta) | `school` | `homework` | `free`.
  - `days`: weekdays 1–7 (1 = Monday) on which the slot **starts**.
  - `from` / `to`: `"HH:MM"`, local time (Africa/Lagos). `from` is inclusive, `to` exclusive. If `to` is earlier than `from` the slot runs past midnight into the next day (e.g. bedtime 21:00–06:00 on Sunday covers Sunday 21:00 to Monday 05:59).
  - Invalid slots (unknown kind, bad time, no days, or `from` equal to `to`) are ignored. A slot cannot cover a whole day.
- `app_categories`: `{"<app id>": "always" | "study" | "fun" | "blocked"}`. An app with no entry is **fun**.
- `daily_caps`: `{"fun_school_day": minutes, "fun_weekend": minutes}`, each a whole number 0–1440. Both are optional: the fun cap is opt-in, and a key that is missing (or not a whole number 0–1440) means **no fun limit** on that kind of day. School days are Monday–Friday, the weekend is Saturday–Sunday.
- State on the device: `locked` (LOCK command), `bedtime_until` (BEDTIME command, see 4.4), today's bonus minutes (BONUS command), and today's fun minutes used.

### 4.2 The mode now
The mode at a moment is the highest-precedence slot covering it: `bedtime` > `quiet` > `school` > `homework` > `free`. With no slot covering it, the mode is `free`.

### 4.3 Decision for an app at a moment
Always-allowed apps (the device's own app, phone, SMS, contacts, clock and the system essentials each platform names) are never blocked, whatever the rules. For any other app, the first rule that blocks wins:

1. **Locked** (`locked`) → block, reason `locked`.
2. **Bedtime** (`bedtime_until` in the future, or the mode is `bedtime`) → block unless category `always`, reason `bedtime`.
3. **Category `blocked`** → block, reason `blocked`.
4. **Mode `quiet`** → block unless `always`, reason `quiet`.
5. **Mode `school` or `homework`** → allow `always` and `study`; block `fun`, reason `school` / `homework`.
6. **Mode `free`** → allow `always` and `study`. Allow `fun`; if today has a fun cap, only while fun minutes used today < today's allowance, else block, reason `fun_time_used`. With no cap for today, `fun` is allowed in free time without limit.
7. Otherwise allow.

**Today's fun allowance** (only when today has a cap) = `fun_school_day` or `fun_weekend` for today + today's bonus minutes (+ earned minutes once the study app exists, §2). With no cap for today there is no allowance: bonus minutes are still stored but have no effect on the decision. Days, bonus and usage reset at local midnight.

The decision also reports `fun_minutes_left` (allowance − used, never below 0; null when today has no cap) and `mode_ends_at` (the local time the current slot ends, or null for `free` with no slot).

### 4.4 Bedtime command and wake-up
`BEDTIME` (SMS or signed command) starts bedtime now and sets `bedtime_until` to the end of the next `bedtime` slot that is in force now or starts within 12 hours; if there is none, to 06:00 the next morning. Bedtime ends by itself at `bedtime_until`. `UNLOCK` ends it at once. A scheduled bedtime slot ends at its `to` time.

### 4.5 Bonus
`BONUS N` (1–240) adds N minutes to **today's** fun allowance only. On a day with no fun cap it changes nothing.
