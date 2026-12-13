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

MB means 1,000,000 bytes everywhere.
