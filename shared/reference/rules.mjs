// Reference implementation of docs/specs/SHARED_RULES.md in plain JavaScript (Node 22, no deps).
// Every platform implementation must produce the same results on shared/test-vectors/*.json.
import crypto from 'node:crypto';

// ---------- 1. codes ----------

export function hotp(secret, counter, digits = 6) {
  const buf = Buffer.alloc(8);
  buf.writeBigUInt64BE(BigInt(counter));
  const h = crypto.createHmac('sha1', secret).update(buf).digest();
  const off = h[h.length - 1] & 0x0f;
  const bin = ((h[off] & 0x7f) << 24) | (h[off + 1] << 16) | (h[off + 2] << 8) | h[off + 3];
  return String(bin % 10 ** digits).padStart(digits, '0');
}

export function totp(secret, unixSeconds, digits = 6, step = 30) {
  return hotp(secret, Math.floor(unixSeconds / step), digits);
}

/** Returns the new last_used counter if accepted, or null if rejected. */
export function acceptHotp(secret, lastUsed, code, window = 20) {
  for (let c = lastUsed + 1; c <= lastUsed + window; c++) if (hotp(secret, c) === code) return c;
  return null;
}

export function acceptTotp(secret, unixSeconds, code) {
  const t = Math.floor(unixSeconds / 30);
  return [t - 1, t, t + 1].some((s) => s >= 0 && hotp(secret, s) === code);
}

const COMMANDS = new Set(['LOCK', 'UNLOCK', 'BEDTIME', 'BONUS', 'DATA', 'STATUS']);

export function parseSms(text) {
  const tok = text.trim().split(/\s+/);
  if (!tok.length || tok[0].toUpperCase() !== 'NOVRIN') return { result: 'not_novrin' };
  if (tok.length < 2) return { result: 'unknown_command' };
  const cmd = tok[1].toUpperCase();
  if (!COMMANDS.has(cmd)) return { result: 'unknown_command' };
  const code = tok[tok.length - 1];
  if (tok.length < 3 || !/^\d{6}$/.test(code)) return { result: 'bad_code_format' };
  const args = tok.slice(2, -1);
  if (['LOCK', 'UNLOCK', 'BEDTIME', 'STATUS'].includes(cmd)) {
    return args.length === 0 ? { result: 'ok', command: cmd, argument: null, code } : { result: 'bad_argument' };
  }
  if (args.length !== 1) return { result: 'bad_argument' };
  const a = args[0].toUpperCase();
  if (cmd === 'BONUS') {
    if (!/^\d+$/.test(a)) return { result: 'bad_argument' };
    const n = Number(a);
    return n >= 1 && n <= 240 ? { result: 'ok', command: cmd, argument: String(n), code } : { result: 'bad_argument' };
  }
  // DATA
  if (a === 'ON' || a === 'OFF') return { result: 'ok', command: cmd, argument: a, code };
  const m = /^\+(\d+)$/.exec(a);
  if (m) {
    const n = Number(m[1]);
    if (n >= 1 && n <= 2048) return { result: 'ok', command: cmd, argument: `+${n}`, code };
  }
  return { result: 'bad_argument' };
}

export function normalisePhone(raw) {
  let d = raw.replace(/[\s\-()]/g, '');
  if (d.startsWith('+')) return '+' + d.slice(1).replace(/\D/g, '');
  d = d.replace(/\D/g, '');
  if (d.startsWith('234')) return '+' + d;
  if (d.startsWith('0') && d.length === 11) return '+234' + d.slice(1);
  return '+' + d;
}

// ---------- 2. earned time ----------

export const PASS_MARK = 60;

export function earnedMinutes(activeMinutes, quizScore, earnRate = 0.5) {
  if (quizScore === null || quizScore === undefined || quizScore < PASS_MARK) return 0;
  return Math.floor(activeMinutes * earnRate + 1e-9);
}

export function spendAllowed(usedToday, dailyCap, requested, balance, bedtime) {
  if (bedtime) return 0;
  return Math.max(0, Math.min(requested, dailyCap - usedToday, balance));
}

export function rolloverExpired(balance, rolloverCap = 60) {
  return Math.max(0, balance - rolloverCap);
}

// ---------- 3. data limits ----------

export const ALWAYS_ALLOWED = new Set(['novrin', 'whatsapp_approved', 'calls_sms']);

/** Monday = 1 ... Sunday = 7 for a YYYY-MM-DD date. */
export function isoWeekday(date) {
  const d = new Date(date + 'T12:00:00Z').getUTCDay();
  return d === 0 ? 7 : d;
}

/**
 * input: { rules, app, date: 'YYYY-MM-DD', time: 'HH:MM', strict (default true), data_off (default false),
 *          bonus_today_mb (default 0), usage: { today_by_app_mb: {app: mb}, week_total_mb, month_total_mb } }
 * today_by_app_mb lists counted apps only; today's total is their sum.
 * returns { decision: 'allow'|'block', reason, remaining_mb }
 */
export function decideData(input) {
  const { rules, app, date, time } = input;
  const strict = input.strict ?? true;
  if (ALWAYS_ALLOWED.has(app)) return { decision: 'allow', reason: 'always_allowed', remaining_mb: null };
  if (input.data_off) return { decision: 'block', reason: 'data_off', remaining_mb: 0 };
  const of = (k) => rules.filter((r) => r.kind === k);
  if (strict && !of('strict_allow').some((r) => r.app === app)) return { decision: 'block', reason: 'strict_not_allowed', remaining_mb: 0 };
  const windows = of('window');
  if (windows.length && !windows.some((r) => time >= r.time_window.from && time < r.time_window.to))
    return { decision: 'block', reason: 'outside_window', remaining_mb: 0 };

  const byApp = input.usage.today_by_app_mb ?? {};
  const todayTotal = Object.values(byApp).reduce((a, b) => a + b, 0);
  const remaining = [];

  const perApp = of('per_app').find((r) => r.app === app);
  if (perApp) {
    const used = byApp[app] ?? 0;
    if (used >= perApp.limit_mb) return { decision: 'block', reason: 'per_app_limit', remaining_mb: 0 };
    remaining.push(perApp.limit_mb - used);
  }

  const dayRule = of('date').find((r) => r.on_date === date) ?? of('weekday').find((r) => r.weekday === isoWeekday(date)) ?? of('daily')[0];
  if (dayRule) {
    const limit = dayRule.limit_mb + (input.bonus_today_mb ?? 0);
    if (todayTotal >= limit) return { decision: 'block', reason: 'daily_limit', remaining_mb: 0 };
    remaining.push(limit - todayTotal);
  }

  for (const [kind, total] of [['weekly', input.usage.week_total_mb], ['monthly', input.usage.month_total_mb]]) {
    const r = of(kind)[0];
    if (!r) continue;
    if ((total ?? 0) >= r.limit_mb) return { decision: 'block', reason: `${kind}_limit`, remaining_mb: 0 };
    remaining.push(r.limit_mb - (total ?? 0));
  }

  return { decision: 'allow', reason: 'within_limits', remaining_mb: remaining.length ? Math.min(...remaining) : null };
}

// ---------- 4. command signatures (DEVICE_SYNC.md section 4) ----------

/** Canonical JSON of a flat payload: keys sorted by code point, no whitespace. Values: string, integer, boolean. */
export function canonicalPayload(payload) {
  const keys = Object.keys(payload).sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  return '{' + keys.map((k) => {
    const v = payload[k];
    if (!(typeof v === 'string' || typeof v === 'boolean' || (typeof v === 'number' && Number.isInteger(v))))
      throw new TypeError(`payload value for ${k} must be a string, integer or boolean`);
    return JSON.stringify(k) + ':' + JSON.stringify(v);
  }).join(',') + '}';
}

export function commandMessage(cmd) {
  return ['novrin-command-v1', cmd.id, cmd.device_id, cmd.kind, canonicalPayload(cmd.payload)].join('\n');
}

export function commandSignature(key, cmd) {
  return crypto.createHmac('sha256', key).update(commandMessage(cmd), 'utf8').digest('hex');
}

const COMMAND_KINDS = new Set(['lock', 'unlock', 'bedtime', 'bonus', 'data', 'apply_rules', 'status', 'setup_mode', 'release', 'locate', 'approve_install']);

/** Device-side check. Returns 'ok' or the reason it is refused. nowIso: device clock, ISO 8601 UTC. */
export function verifyCommand(key, cmd, nowIso) {
  let expected;
  try { expected = commandSignature(key, cmd); } catch { return 'bad_payload'; }
  const a = Buffer.from(expected, 'hex');
  const b = Buffer.from(String(cmd.signature ?? ''), 'hex');
  if (a.length !== b.length || !crypto.timingSafeEqual(a, b)) return 'bad_signature';
  if (!COMMAND_KINDS.has(cmd.kind)) return 'unknown_kind';
  const p = cmd.payload;
  if (typeof p.expires_at !== 'string' || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/.test(p.expires_at)) return 'bad_payload';
  if (nowIso >= p.expires_at) return 'expired';
  const extra = Object.keys(p).filter((k) => k !== 'expires_at');
  const only = (...ks) => extra.length === ks.length && ks.every((k) => extra.includes(k));
  switch (cmd.kind) {
    case 'bedtime': if (!only('on') || typeof p.on !== 'boolean') return 'bad_payload'; break;
    case 'bonus': if (!only('minutes') || !Number.isInteger(p.minutes) || p.minutes < 1 || p.minutes > 240) return 'bad_payload'; break;
    case 'setup_mode': if (!only('minutes') || !Number.isInteger(p.minutes) || p.minutes < 0 || p.minutes > 240) return 'bad_payload'; break;
    case 'data':
      if (p.mode === 'on' || p.mode === 'off') { if (!only('mode')) return 'bad_payload'; }
      else if (p.mode === 'add') { if (!only('mode', 'mb') || !Number.isInteger(p.mb) || p.mb < 1 || p.mb > 2048) return 'bad_payload'; }
      else return 'bad_payload';
      break;
    case 'approve_install': {
      const optional = extra.includes('package');
      if (!(optional ? only('app_name', 'minutes', 'package') : only('app_name', 'minutes'))) return 'bad_payload';
      if (typeof p.app_name !== 'string' || p.app_name.length < 1 || p.app_name.length > 100 || !p.app_name.trim()
        || /[\u0000-\u001f\u007f]/.test(p.app_name)) return 'bad_payload';
      if (!Number.isInteger(p.minutes) || p.minutes < 1 || p.minutes > 240) return 'bad_payload';
      if (optional && (typeof p.package !== 'string' || p.package.length > 255 || !/^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+$/.test(p.package))) return 'bad_payload';
      break;
    }
    default: if (extra.length) return 'bad_payload';
  }
  return 'ok';
}

// ---------- 5. schedules, app categories and fun time (section 4) ----------

/** Slot kinds, highest precedence first. */
export const SLOT_KINDS = ['bedtime', 'quiet', 'school', 'homework', 'free'];
const APP_CATEGORIES = new Set(['always', 'study', 'fun', 'blocked']);
const HH_MM = /^([01]\d|2[0-3]):[0-5]\d$/;
const DAY = 1440;
const asObject = (x) => (x !== null && typeof x === 'object' && !Array.isArray(x) ? x : {});
const wholeIn = (n, lo, hi) => typeof n === 'number' && Number.isInteger(n) && n >= lo && n <= hi;

/**
 * Tolerant read of a rule_set row ({ modes: { slots }, app_categories, daily_caps }). Invalid slots are ignored (days
 * entries that are not 1-7 are dropped; a slot with none left is invalid; from equal to to is invalid), unknown
 * categories are ignored (the app is then fun), and a cap that is missing or not a whole number 0-1440 is null (no limit).
 * returns { slots: [{ kind, days, from, to }], app_categories: Map, fun_school_day, fun_weekend } (caps: minutes or null)
 */
export function parseRuleSet(row) {
  const r = asObject(row);
  const rawSlots = asObject(r.modes).slots;
  const slots = (Array.isArray(rawSlots) ? rawSlots : []).flatMap((x) => {
    const s = asObject(x);
    const days = (Array.isArray(s.days) ? s.days : []).filter((d) => wholeIn(d, 1, 7));
    const time = (t) => typeof t === 'string' && HH_MM.test(t);
    if (!SLOT_KINDS.includes(s.kind) || !days.length || !time(s.from) || !time(s.to) || s.from === s.to) return [];
    return [{ kind: s.kind, days, from: s.from, to: s.to }];
  });
  const app_categories = new Map(Object.entries(asObject(r.app_categories)).filter(([, c]) => APP_CATEGORIES.has(c)));
  const caps = asObject(r.daily_caps);
  const cap = (v) => (wholeIn(v, 0, DAY) ? v : null);
  return { slots, app_categories, fun_school_day: cap(caps.fun_school_day), fun_weekend: cap(caps.fun_weekend) };
}

/** 'YYYY-MM-DDTHH:MM' local time <-> minutes since 1970-01-01T00:00 (Africa/Lagos has no DST, so plain arithmetic). */
const toMinutes = (s) => Date.UTC(+s.slice(0, 4), +s.slice(5, 7) - 1, +s.slice(8, 10), +s.slice(11, 13), +s.slice(14, 16)) / 60000;
const fromMinutes = (m) => new Date(m * 60000).toISOString().slice(0, 16);
const hhmm = (t) => +t.slice(0, 2) * 60 + +t.slice(3, 5);
const weekdayOf = (m) => { const d = new Date(m * 60000).getUTCDay(); return d === 0 ? 7 : d; };

/** The slot's runs that start yesterday, today or tomorrow: [{ start, end }] in minutes. to < from runs past midnight. */
function occurrences(slot, now) {
  const today = Math.floor(now / DAY) * DAY;
  const from = hhmm(slot.from);
  const to = hhmm(slot.to);
  return [-1, 0, 1].map((k) => today + k * DAY)
    .filter((day) => slot.days.includes(weekdayOf(day)))
    .map((day) => ({ start: day + from, end: day + to + (to <= from ? DAY : 0) }));
}

/** Section 4.2: { mode, ends } with ends in minutes, or null for free with no slot. */
function modeAt(slots, now) {
  const covering = slots.flatMap((s) => occurrences(s, now).filter((o) => o.start <= now && now < o.end).map((o) => ({ kind: s.kind, end: o.end })));
  if (!covering.length) return { mode: 'free', ends: null };
  const mode = SLOT_KINDS.find((k) => covering.some((c) => c.kind === k));
  return { mode, ends: Math.max(...covering.filter((c) => c.kind === mode).map((c) => c.end)) };
}

/**
 * Section 4.3. input: { rules (from parseRuleSet), app, always_allowed (platform decides), now: 'YYYY-MM-DDTHH:MM',
 *   state: { locked, bedtime_until ('YYYY-MM-DDTHH:MM' or null), bonus_minutes_today, fun_minutes_used_today } }
 * returns { decision, reason (null when allowed), mode, fun_minutes_left (null when today has no cap), mode_ends_at }
 */
export function decideSchedule(input) {
  const { rules, app } = input;
  const st = input.state ?? {};
  const now = toMinutes(input.now);
  const weekend = isoWeekday(input.now.slice(0, 10)) >= 6;
  const cap = weekend ? rules.fun_weekend : rules.fun_school_day;
  const allowance = cap === null ? null : cap + (st.bonus_minutes_today ?? 0);
  const used = st.fun_minutes_used_today ?? 0;
  const { mode, ends } = modeAt(rules.slots, now);
  const out = (decision, reason) => ({
    decision, reason, mode, fun_minutes_left: allowance === null ? null : Math.max(0, allowance - used), mode_ends_at: ends === null ? null : fromMinutes(ends),
  });
  if (input.always_allowed) return out('allow', null);
  const category = rules.app_categories.get(app) ?? 'fun';
  if (st.locked) return out('block', 'locked');
  const bedtimeCommand = st.bedtime_until != null && toMinutes(st.bedtime_until) > now;
  if ((bedtimeCommand || mode === 'bedtime') && category !== 'always') return out('block', 'bedtime');
  if (category === 'blocked') return out('block', 'blocked');
  if (mode === 'quiet' && category !== 'always') return out('block', 'quiet');
  if ((mode === 'school' || mode === 'homework') && category === 'fun') return out('block', mode);
  if (mode === 'free' && category === 'fun' && allowance !== null && used >= allowance) return out('block', 'fun_time_used');
  return out('allow', null);
}

/**
 * Section 4.4: bedtime_until for a BEDTIME command at now. The end of a bedtime slot in force now (the latest end if
 * several), else of the earliest one starting after now and at most 12 hours ahead, else the first 06:00 after now.
 */
export function bedtimeUntil(slots, nowLocal) {
  const now = toMinutes(nowLocal);
  const runs = slots.filter((s) => s.kind === 'bedtime').flatMap((s) => occurrences(s, now));
  let pick = runs.filter((o) => o.start <= now && now < o.end);
  if (!pick.length) {
    const soon = runs.filter((o) => o.start > now && o.start <= now + 12 * 60);
    const first = Math.min(...soon.map((o) => o.start));
    pick = soon.filter((o) => o.start === first);
  }
  if (pick.length) return fromMinutes(Math.max(...pick.map((o) => o.end)));
  const six = Math.floor(now / DAY) * DAY + 6 * 60;
  return fromMinutes(six > now ? six : six + DAY);
}
