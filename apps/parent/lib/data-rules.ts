// Pure validation and save planning for the Data limits page. No I/O, so it is unit-tested (tests/data-rules.test.ts).
import { DEFAULT_CONTROLS, appRows, type AppRow } from "./device-controls";

export const DATA_RULE_KINDS = ["daily", "date", "weekday", "weekly", "monthly", "per_app", "window", "strict_allow"] as const;
export type DataRuleKind = (typeof DATA_RULE_KINDS)[number];
export const NETWORKS = ["mobile", "wifi"] as const;
export type Network = (typeof NETWORKS)[number];

export const MAX_MB = 100000;
export const BYTES_PER_MB = 1_000_000;
export const WEEKDAYS = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]; // index + 1 = weekday

/** One data_rule row as stored: only the fields its kind uses are set, the rest are null. */
export type DataRuleValue = {
  kind: DataRuleKind;
  network: Network;
  app: string | null;
  on_date: string | null;
  weekday: number | null;
  limit_mb: number | null;
  time_window: { from: string; to: string } | null;
};
export type StoredRule = DataRuleValue & { id: string };

export type RuleResult = { ok: true; value: DataRuleValue } | { ok: false; errors: Record<string, string> };

const TIME_RE = /^([01]\d|2[0-3]):[0-5]\d$/;
const APP_RE = /^[A-Za-z0-9._-]{1,100}$/;

function isRealDate(s: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(s)) return false;
  const d = new Date(s + "T00:00:00Z");
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === s;
}

/**
 * Checks one submitted rule. Form fields: kind, network, and by kind: limit_mb (every kind but window and
 * strict_allow), app (per_app, strict_allow), on_date (date), weekday (weekday), from + to (window).
 * per_app may instead send pick, an app chosen from the list: it wins over a typed app, but only a package in
 * `reported` (the apps the child's phones sent) is accepted.
 */
export function parseDataRuleForm(form: FormData, reported: ReadonlySet<string> = new Set()): RuleResult {
  const get = (k: string) => String(form.get(k) ?? "").trim();
  const errors: Record<string, string> = {};
  const kind = get("kind") as DataRuleKind;
  if (!DATA_RULE_KINDS.includes(kind)) return { ok: false, errors: { form: "Unknown kind of limit." } };
  const network = (get("network") || "mobile") as Network;
  if (!NETWORKS.includes(network)) errors.network = "Choose mobile data or Wi-Fi.";

  const value: DataRuleValue = { kind, network, app: null, on_date: null, weekday: null, limit_mb: null, time_window: null };

  if (kind !== "window" && kind !== "strict_allow") {
    const mb = get("limit_mb");
    if (!/^\d+$/.test(mb) || Number(mb) > MAX_MB) errors.limit_mb = `Enter a whole number of MB from 0 to ${MAX_MB}.`;
    else value.limit_mb = Number(mb);
  }
  if (kind === "per_app" || kind === "strict_allow") {
    const pick = kind === "per_app" ? get("pick") : "";
    const app = pick || get("app");
    if (pick && !reported.has(pick)) errors.app = "That app is not on the phone's list. Choose it again, or type its name below.";
    else if (!APP_RE.test(app)) errors.app = "Enter the app name, e.g. com.whatsapp (letters, digits, dots, dashes; up to 100).";
    else value.app = app;
  }
  if (kind === "date") {
    const d = get("on_date");
    if (!isRealDate(d)) errors.on_date = "Choose a date.";
    else value.on_date = d;
  }
  if (kind === "weekday") {
    const w = get("weekday");
    if (!/^[1-7]$/.test(w)) errors.weekday = "Choose a day of the week.";
    else value.weekday = Number(w);
  }
  if (kind === "window") {
    const from = get("from");
    const to = get("to");
    if (!TIME_RE.test(from) || !TIME_RE.test(to)) errors.window = "Enter both times as HH:MM.";
    else if (from >= to) errors.window = "The start time must be before the end time.";
    else value.time_window = { from, to };
  }

  return Object.keys(errors).length ? { ok: false, errors } : { ok: true, value };
}

/** Rows that may exist at most once per child: two rules with the same key are the same limit. */
function sameKey(a: DataRuleValue, b: DataRuleValue): boolean {
  if (a.kind !== b.kind || a.network !== b.network) return false;
  switch (a.kind) {
    case "daily": case "weekly": case "monthly": return true;
    case "date": return a.on_date === b.on_date;
    case "weekday": return a.weekday === b.weekday;
    case "per_app": case "strict_allow": return a.app === b.app;
    case "window": return a.time_window?.from === b.time_window?.from && a.time_window?.to === b.time_window?.to;
  }
}

/**
 * How to save a rule against the child's existing rules: a rule with the same key (one daily/weekly/monthly per
 * network, one per date, weekday or app, no identical windows) is replaced in place by updating it; any further
 * duplicates are deleted. Otherwise the rule is inserted.
 */
export function planRuleSave(existing: StoredRule[], value: DataRuleValue): { updateId: string | null; deleteIds: string[] } {
  const matches = existing.filter((r) => sameKey(r, value)).map((r) => r.id);
  return { updateId: matches[0] ?? null, deleteIds: matches.slice(1) };
}

/** Today's date (YYYY-MM-DD) in Africa/Lagos, the day data_usage rows are keyed by. */
export function lagosDate(now: Date): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Africa/Lagos", year: "numeric", month: "2-digit", day: "2-digit" }).format(now);
}

/** Monday = 1 ... Sunday = 7 for a YYYY-MM-DD date. */
function weekdayOf(date: string): number {
  const d = new Date(date + "T12:00:00Z").getUTCDay();
  return d === 0 ? 7 : d;
}

/** The limit that applies on a date, same precedence as the devices use: date, then weekday, then daily. */
export function dayLimit(rules: DataRuleValue[], date: string): { limit_mb: number; source: "date" | "weekday" | "daily" } | null {
  const date_ = rules.find((r) => r.kind === "date" && r.on_date === date);
  if (date_?.limit_mb != null) return { limit_mb: date_.limit_mb, source: "date" };
  const wd = rules.find((r) => r.kind === "weekday" && r.weekday === weekdayOf(date));
  if (wd?.limit_mb != null) return { limit_mb: wd.limit_mb, source: "weekday" };
  const daily = rules.find((r) => r.kind === "daily");
  if (daily?.limit_mb != null) return { limit_mb: daily.limit_mb, source: "daily" };
  return null;
}

/** Sums usage rows (across devices) per app, in MB (1 MB = 1,000,000 bytes), biggest first. */
export function usageByApp(rows: { app: string; bytes: number }[]): { app: string; mb: number }[] {
  const by = new Map<string, number>();
  for (const r of rows) by.set(r.app, (by.get(r.app) ?? 0) + Number(r.bytes));
  return [...by].map(([app, bytes]) => ({ app, mb: bytes / BYTES_PER_MB })).sort((a, b) => b.mb - a.mb || a.app.localeCompare(b.app));
}

/** "12.3 MB", rounded to one decimal place. */
export function formatMb(mb: number): string {
  return `${Math.round(mb * 10) / 10} MB`;
}

/** Package -> the app's name as the child's phones report it (first non-empty label), for showing apps by name. */
export function appLabels(reported: { package: string; label: string }[]): Map<string, string> {
  const labels = new Map<string, string>();
  for (const r of reported) if (r.label.trim() && !labels.has(r.package)) labels.set(r.package, r.label.trim());
  return labels;
}

/** The app's name when a phone reported one, otherwise its package. */
export function appName(labels: ReadonlyMap<string, string>, pkg: string): string {
  return labels.get(pkg) ?? pkg;
}

/** One row of the Strict mode list: an app, and the id of its strict_allow rule when it is allowed. */
export type AllowRow = AppRow & { ruleId: string | null };

/**
 * The child's reported apps (merged across phones, see appRows) marked with their strict_allow rule, plus allowed
 * apps that no phone reports (installed: false). Sorted by name.
 */
export function allowRows(reported: { package: string; label: string; system: boolean }[], allowed: { id: string; app: string | null }[]): AllowRow[] {
  const ids = new Map<string, string>();
  for (const r of allowed) if (r.app && !ids.has(r.app)) ids.set(r.app, r.id);
  const rows: AllowRow[] = appRows(reported, DEFAULT_CONTROLS).map((a) => ({ ...a, ruleId: ids.get(a.package) ?? null }));
  for (const [pkg, id] of ids) {
    if (!rows.some((a) => a.package === pkg)) rows.push({ package: pkg, label: "", system: false, installed: false, state: "on", protect: false, ruleId: id });
  }
  const name = (a: AllowRow) => (a.label || a.package).toLowerCase();
  return rows.sort((a, b) => name(a).localeCompare(name(b)));
}
