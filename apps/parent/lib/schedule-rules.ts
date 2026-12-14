// Schedules, app categories and fun time a parent sets per child (docs/specs/SHARED_RULES.md §4), stored in three
// rule_set columns: modes {"slots": [...]}, app_categories {"<package>": category} and daily_caps. Pure: no I/O, so it
// is unit-tested (tests/schedule-rules.test.ts). Reads are tolerant (invalid entries are ignored, as the phones do);
// a save changes one column only and keeps every stored key it does not change.
import { DEFAULT_CONTROLS, NOVRIN_PACKAGE, appRows, isPackageName } from "@/lib/device-controls";
import type { Json } from "@/lib/database.types";

export const SLOT_KINDS = ["bedtime", "quiet", "school", "homework", "free"] as const;
export type SlotKind = (typeof SLOT_KINDS)[number];
export type Slot = { kind: SlotKind; days: number[]; from: string; to: string };

export const CATEGORIES = ["always", "study", "fun", "blocked"] as const;
export type Category = (typeof CATEGORIES)[number];

/** Fun minutes per day; null is no limit (the cap is opt-in, SHARED_RULES §4.1). */
export type DailyCaps = { fun_school_day: number | null; fun_weekend: number | null };
export const NO_CAPS: DailyCaps = { fun_school_day: null, fun_weekend: null };
export const MAX_CAP_MINUTES = 720;
export const MAX_SLOTS = 50;
export const MAX_CATEGORY_ENTRIES = 500;

const TIME_RE = /^([01]\d|2[0-3]):[0-5]\d$/;
const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
/** The stored JSON object as-is (so a save can keep keys it does not change), or {} if it is not an object. */
const raw = (json: unknown): Record<string, unknown> => (isObject(json) ? json : {});
const usable = (p: string) => isPackageName(p) && p !== NOVRIN_PACKAGE;

/** A stored slot as the phones read it, or null if it is invalid (unknown kind, bad time, from equal to to, no valid day). */
export function parseSlot(v: unknown): Slot | null {
  if (!isObject(v)) return null;
  const { kind, days, from, to } = v;
  if (!(SLOT_KINDS as readonly unknown[]).includes(kind)) return null;
  if (typeof from !== "string" || typeof to !== "string" || !TIME_RE.test(from) || !TIME_RE.test(to) || from === to) return null;
  if (!Array.isArray(days)) return null;
  const valid = [...new Set(days.filter((d): d is number => Number.isInteger(d) && d >= 1 && d <= 7))].sort((a, b) => a - b);
  if (valid.length === 0) return null;
  return { kind: kind as SlotKind, days: valid, from, to };
}

/** Tolerant read of rule_set.modes: the valid slots, at most 50. */
export function parseSlots(modes: unknown): Slot[] {
  const slots = raw(modes).slots;
  return Array.isArray(slots) ? slots.map(parseSlot).filter((s): s is Slot => s !== null).slice(0, MAX_SLOTS) : [];
}

/** Tolerant read of rule_set.app_categories: valid packages with a known category other than fun (absent = fun). */
export function parseCategories(json: unknown): Record<string, Exclude<Category, "fun">> {
  const out: Record<string, Exclude<Category, "fun">> = {};
  for (const [p, c] of Object.entries(raw(json))) {
    if (Object.keys(out).length >= MAX_CATEGORY_ENTRIES) break;
    if (usable(p) && (c === "always" || c === "study" || c === "blocked")) out[p] = c;
  }
  return out;
}

const minutes = (v: unknown) =>
  Number.isInteger(v) && (v as number) >= 0 && (v as number) <= MAX_CAP_MINUTES ? (v as number) : null;

/** Tolerant read of rule_set.daily_caps: a missing or invalid value is null (no limit). */
export function parseCaps(json: unknown): DailyCaps {
  const o = raw(json);
  return { fun_school_day: minutes(o.fun_school_day), fun_weekend: minutes(o.fun_weekend) };
}

/** One change a parent submits from the Schedule and apps page. */
export type ScheduleChange =
  | { change: "caps"; caps: DailyCaps }
  | { change: "add_slot"; slot: Slot }
  | { change: "remove_slot"; slot: Slot }
  | { change: "category"; package: string; category: Category };

type Errors = Record<string, string>;
export type ScheduleChangeResult = { ok: true; value: ScheduleChange } | { ok: false; errors: Errors };

const NOVRIN_ERROR = "Novrin Kids always works. It can't be put in a category.";
const PACKAGE_ERROR = "Enter the app's package name, e.g. com.zhiliaoapp.musically (letters, digits and dots).";

function slotField(form: FormData, get: (k: string) => string): { ok: true; slot: Slot } | { ok: false; errors: Errors } {
  const errors: Errors = {};
  const kind = get("kind");
  if (!(SLOT_KINDS as readonly string[]).includes(kind)) errors.kind = "Choose what kind of time this is.";
  const days = form.getAll("days").map((d) => String(d));
  const dayNums = [...new Set(days.map(Number))].sort((a, b) => a - b);
  if (dayNums.length === 0) errors.days = "Tick at least one day.";
  else if (days.some((d) => !/^[1-7]$/.test(d))) errors.days = "Choose days from Monday to Sunday.";
  const from = get("from");
  const to = get("to");
  if (!TIME_RE.test(from) || !TIME_RE.test(to)) errors.time = "Enter both times as HH:MM, e.g. 21:00.";
  else if (from === to) errors.time = "The start and end times must be different.";
  if (Object.keys(errors).length) return { ok: false, errors };
  return { ok: true, slot: { kind: kind as SlotKind, days: dayNums, from, to } };
}

/** An empty field is no limit (null). */
function capField(get: (k: string) => string, name: keyof DailyCaps, errors: Errors): number | null {
  const v = get(name);
  if (v === "") return null;
  const n = /^\d+$/.test(v) ? Number(v) : NaN;
  if (!(n <= MAX_CAP_MINUTES)) errors[name] = `Enter whole minutes from 0 to ${MAX_CAP_MINUTES}.`;
  return n;
}

/**
 * Checks one submitted change. Form fields: change, and by change: fun_school_day + fun_weekend (minutes, empty = no
 * limit) for caps;
 * kind + days (repeated, 1–7) + from + to (HH:MM) for add_slot and remove_slot; package + category for category.
 */
export function parseScheduleForm(form: FormData): ScheduleChangeResult {
  const get = (k: string) => String(form.get(k) ?? "").trim();
  const change = get("change");
  switch (change) {
    case "caps": {
      const errors: Errors = {};
      const caps = { fun_school_day: capField(get, "fun_school_day", errors), fun_weekend: capField(get, "fun_weekend", errors) };
      return Object.keys(errors).length ? { ok: false, errors } : { ok: true, value: { change, caps } };
    }
    case "add_slot": case "remove_slot": {
      const s = slotField(form, get);
      return s.ok ? { ok: true, value: { change, slot: s.slot } } : s;
    }
    case "category": {
      const pkg = get("package");
      if (pkg === NOVRIN_PACKAGE) return { ok: false, errors: { package: NOVRIN_ERROR } };
      if (!isPackageName(pkg)) return { ok: false, errors: { package: PACKAGE_ERROR } };
      const category = get("category");
      if (!(CATEGORIES as readonly string[]).includes(category)) return { ok: false, errors: { category: "Choose Always, Study, Fun or Blocked." } };
      return { ok: true, value: { change, package: pkg, category: category as Category } };
    }
    default:
      return { ok: false, errors: { form: "Unknown setting." } };
  }
}

/** The stored columns a change reads; each change writes exactly one of them. */
export type StoredSchedule = { modes?: unknown; app_categories?: unknown; daily_caps?: unknown } | null;
export type RuleSetPatch = { modes: Json } | { app_categories: Json } | { daily_caps: Json };
export type SchedulePatchResult = { ok: true; patch: RuleSetPatch } | { ok: false; errors: Errors };

const sameSlot = (a: Slot, b: Slot) =>
  a.kind === b.kind && a.from === b.from && a.to === b.to && a.days.join() === b.days.join();

/**
 * The one rule_set column a change sets, with its new value computed from what is stored: other keys in that column
 * are kept, and the other columns are not part of the patch.
 */
export function patchSchedule(stored: StoredSchedule, value: ScheduleChange): SchedulePatchResult {
  switch (value.change) {
    case "caps": {
      // A cap set to no limit removes its key, so the phones see no cap for that kind of day.
      const caps: Record<string, unknown> = { ...raw(stored?.daily_caps) };
      for (const k of ["fun_school_day", "fun_weekend"] as const) {
        const v = value.caps[k];
        if (v === null) delete caps[k];
        else caps[k] = v;
      }
      return { ok: true, patch: { daily_caps: caps as Json } };
    }
    case "add_slot": case "remove_slot": {
      const slots = parseSlots(stored?.modes);
      let next: Slot[];
      if (value.change === "add_slot") {
        if (slots.length >= MAX_SLOTS) return { ok: false, errors: { form: `You can have up to ${MAX_SLOTS} time slots. Remove one first.` } };
        next = [...slots, value.slot];
      } else {
        const i = slots.findIndex((s) => sameSlot(s, value.slot));
        next = i < 0 ? slots : [...slots.slice(0, i), ...slots.slice(i + 1)];
      }
      return { ok: true, patch: { modes: { ...raw(stored?.modes), slots: next } } };
    }
    case "category": {
      const cats = { ...raw(stored?.app_categories) };
      const had = Object.hasOwn(cats, value.package);
      delete cats[value.package];
      if (value.category !== "fun") {
        if (!had && Object.keys(cats).length >= MAX_CATEGORY_ENTRIES) {
          return { ok: false, errors: { form: `You can set up to ${MAX_CATEGORY_ENTRIES} apps. Set some back to Fun first.` } };
        }
        cats[value.package] = value.category;
      }
      return { ok: true, patch: { app_categories: cats as Json } };
    }
  }
}

/** One app row for the page: reported apps from all of a child's devices, plus apps with a category not installed anywhere. */
export type CategoryRow = { package: string; label: string; system: boolean; installed: boolean; category: Category };

/**
 * The child's reported apps merged and sorted as on Phone controls (appRows: Novrin Kids left out), each with its
 * category, plus any app with a category that no device reports.
 */
export function categoryRows(reported: { package: string; label: string; system: boolean }[], categories: Record<string, Category>): CategoryRow[] {
  const rows: CategoryRow[] = appRows(reported, DEFAULT_CONTROLS)
    .map((a) => ({ package: a.package, label: a.label, system: a.system, installed: a.installed, category: categories[a.package] ?? "fun" }));
  const seen = new Set(rows.map((r) => r.package));
  for (const [p, c] of Object.entries(categories)) {
    if (!seen.has(p)) rows.push({ package: p, label: "", system: false, installed: false, category: c });
  }
  const name = (a: CategoryRow) => (a.label || a.package).toLowerCase();
  return rows.sort((a, b) => name(a).localeCompare(name(b)));
}

/** Whether a row is shown: system apps only when asked for, unless the parent has given them a category. */
export const isCategoryShown = (a: CategoryRow, showSystem: boolean) => showSystem || !a.system || a.category !== "fun";

/** Whether a slot runs past midnight into the next day (to earlier than from). */
export const pastMidnight = (s: Slot) => s.to < s.from;
