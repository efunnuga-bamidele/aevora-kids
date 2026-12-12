// TypeScript port of shared/reference/rules.mjs (docs/specs/SHARED_RULES.md).
// Must pass every case in shared/test-vectors/*.json (see tests/rules.test.ts).
// Server only: uses node:crypto. Never import this from a Client Component.
import "server-only";
import crypto from "node:crypto";

// ---------- 1. codes ----------

export const HOTP_WINDOW = 20;

export function hotp(secret: Uint8Array, counter: number, digits = 6): string {
  const buf = Buffer.alloc(8);
  buf.writeBigUInt64BE(BigInt(counter));
  const h = crypto.createHmac("sha1", secret).update(buf).digest();
  const off = h[h.length - 1] & 0x0f;
  const bin = ((h[off] & 0x7f) << 24) | (h[off + 1] << 16) | (h[off + 2] << 8) | h[off + 3];
  return String(bin % 10 ** digits).padStart(digits, "0");
}

export function totp(secret: Uint8Array, unixSeconds: number, digits = 6, step = 30): string {
  return hotp(secret, Math.floor(unixSeconds / step), digits);
}

/** Returns the new last_used counter if accepted, or null if rejected. */
export function acceptHotp(secret: Uint8Array, lastUsed: number, code: string, window = HOTP_WINDOW): number | null {
  for (let c = lastUsed + 1; c <= lastUsed + window; c++) if (hotp(secret, c) === code) return c;
  return null;
}

export function acceptTotp(secret: Uint8Array, unixSeconds: number, code: string): boolean {
  const t = Math.floor(unixSeconds / 30);
  return [t - 1, t, t + 1].some((s) => s >= 0 && hotp(secret, s) === code);
}

export type SmsCommand = "LOCK" | "UNLOCK" | "BEDTIME" | "BONUS" | "DATA" | "STATUS";
export type ParsedSms =
  | { result: "ok"; command: SmsCommand; argument: string | null; code: string }
  | { result: "not_aevora" | "unknown_command" | "bad_argument" | "bad_code_format" };

const COMMANDS = new Set<string>(["LOCK", "UNLOCK", "BEDTIME", "BONUS", "DATA", "STATUS"]);
const NO_ARG = new Set<string>(["LOCK", "UNLOCK", "BEDTIME", "STATUS"]);

export function parseSms(text: string): ParsedSms {
  const tok = text.trim().split(/\s+/);
  if (!tok.length || tok[0].toUpperCase() !== "AEVORA") return { result: "not_aevora" };
  if (tok.length < 2) return { result: "unknown_command" };
  const cmd = tok[1].toUpperCase();
  if (!COMMANDS.has(cmd)) return { result: "unknown_command" };
  const command = cmd as SmsCommand;
  const code = tok[tok.length - 1];
  if (tok.length < 3 || !/^\d{6}$/.test(code)) return { result: "bad_code_format" };
  const args = tok.slice(2, -1);
  if (NO_ARG.has(cmd)) {
    return args.length === 0 ? { result: "ok", command, argument: null, code } : { result: "bad_argument" };
  }
  if (args.length !== 1) return { result: "bad_argument" };
  const a = args[0].toUpperCase();
  if (cmd === "BONUS") {
    if (!/^\d+$/.test(a)) return { result: "bad_argument" };
    const n = Number(a);
    return n >= 1 && n <= 240 ? { result: "ok", command, argument: String(n), code } : { result: "bad_argument" };
  }
  // DATA
  if (a === "ON" || a === "OFF") return { result: "ok", command, argument: a, code };
  const m = /^\+(\d+)$/.exec(a);
  if (m) {
    const n = Number(m[1]);
    if (n >= 1 && n <= 2048) return { result: "ok", command, argument: `+${n}`, code };
  }
  return { result: "bad_argument" };
}

export function normalisePhone(raw: string): string {
  let d = raw.replace(/[\s\-()]/g, "");
  if (d.startsWith("+")) return "+" + d.slice(1).replace(/\D/g, "");
  d = d.replace(/\D/g, "");
  if (d.startsWith("234")) return "+" + d;
  if (d.startsWith("0") && d.length === 11) return "+234" + d.slice(1);
  return "+" + d;
}

// ---------- 2. earned time ----------

export const PASS_MARK = 60;

export function earnedMinutes(activeMinutes: number, quizScore: number | null | undefined, earnRate = 0.5): number {
  if (quizScore === null || quizScore === undefined || quizScore < PASS_MARK) return 0;
  return Math.floor(activeMinutes * earnRate + 1e-9);
}

export function spendAllowed(usedToday: number, dailyCap: number, requested: number, balance: number, bedtime: boolean): number {
  if (bedtime) return 0;
  return Math.max(0, Math.min(requested, dailyCap - usedToday, balance));
}

export function rolloverExpired(balance: number, rolloverCap = 60): number {
  return Math.max(0, balance - rolloverCap);
}

// ---------- 3. data limits ----------

export const ALWAYS_ALLOWED = new Set(["aevora", "whatsapp_approved", "calls_sms"]);

export type DataRule =
  | { kind: "strict_allow"; app: string }
  | { kind: "per_app"; app: string; limit_mb: number }
  | { kind: "daily"; limit_mb: number }
  | { kind: "weekly"; limit_mb: number }
  | { kind: "monthly"; limit_mb: number }
  | { kind: "weekday"; weekday: number; limit_mb: number }
  | { kind: "date"; on_date: string; limit_mb: number }
  | { kind: "window"; time_window: { from: string; to: string } };

export type DataInput = {
  rules: DataRule[];
  app: string;
  date: string; // YYYY-MM-DD, Africa/Lagos
  time: string; // HH:MM
  strict?: boolean;
  data_off?: boolean;
  bonus_today_mb?: number;
  usage: { today_by_app_mb?: Record<string, number>; week_total_mb?: number; month_total_mb?: number };
};

export type DataDecision = {
  decision: "allow" | "block";
  reason:
    | "always_allowed" | "data_off" | "strict_not_allowed" | "outside_window"
    | "per_app_limit" | "daily_limit" | "weekly_limit" | "monthly_limit" | "within_limits";
  remaining_mb: number | null;
};

/** Monday = 1 ... Sunday = 7 for a YYYY-MM-DD date. */
export function isoWeekday(date: string): number {
  const d = new Date(date + "T12:00:00Z").getUTCDay();
  return d === 0 ? 7 : d;
}

export function decideData(input: DataInput): DataDecision {
  const { rules, app, date, time } = input;
  const strict = input.strict ?? true;
  if (ALWAYS_ALLOWED.has(app)) return { decision: "allow", reason: "always_allowed", remaining_mb: null };
  if (input.data_off) return { decision: "block", reason: "data_off", remaining_mb: 0 };
  const of = <K extends DataRule["kind"]>(k: K) => rules.filter((r): r is Extract<DataRule, { kind: K }> => r.kind === k);
  if (strict && !of("strict_allow").some((r) => r.app === app)) return { decision: "block", reason: "strict_not_allowed", remaining_mb: 0 };
  const windows = of("window");
  if (windows.length && !windows.some((r) => time >= r.time_window.from && time < r.time_window.to))
    return { decision: "block", reason: "outside_window", remaining_mb: 0 };

  const byApp = input.usage.today_by_app_mb ?? {};
  const todayTotal = Object.values(byApp).reduce((a, b) => a + b, 0);
  const remaining: number[] = [];

  const perApp = of("per_app").find((r) => r.app === app);
  if (perApp) {
    const used = byApp[app] ?? 0;
    if (used >= perApp.limit_mb) return { decision: "block", reason: "per_app_limit", remaining_mb: 0 };
    remaining.push(perApp.limit_mb - used);
  }

  const dayRule = of("date").find((r) => r.on_date === date) ?? of("weekday").find((r) => r.weekday === isoWeekday(date)) ?? of("daily")[0];
  if (dayRule) {
    const limit = dayRule.limit_mb + (input.bonus_today_mb ?? 0);
    if (todayTotal >= limit) return { decision: "block", reason: "daily_limit", remaining_mb: 0 };
    remaining.push(limit - todayTotal);
  }

  for (const [kind, total] of [["weekly", input.usage.week_total_mb], ["monthly", input.usage.month_total_mb]] as const) {
    const r = of(kind)[0];
    if (!r) continue;
    if ((total ?? 0) >= r.limit_mb) return { decision: "block", reason: `${kind}_limit`, remaining_mb: 0 };
    remaining.push(r.limit_mb - (total ?? 0));
  }

  return { decision: "allow", reason: "within_limits", remaining_mb: remaining.length ? Math.min(...remaining) : null };
}
