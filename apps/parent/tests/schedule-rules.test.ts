import { describe, expect, it } from "vitest";
import {
  MAX_CATEGORY_ENTRIES, NO_CAPS, MAX_SLOTS, categoryRows, isCategoryShown, parseCaps, parseCategories, parseScheduleForm,
  parseSlot, parseSlots, pastMidnight, patchSchedule, type ScheduleChange, type Slot,
} from "@/lib/schedule-rules";

const form = (o: Record<string, string | string[]>) => {
  const f = new FormData();
  Object.entries(o).forEach(([k, v]) => (Array.isArray(v) ? v : [v]).forEach((x) => f.append(k, x)));
  return f;
};
const bedtime: Slot = { kind: "bedtime", days: [7], from: "21:00", to: "06:00" };
const school: Slot = { kind: "school", days: [1, 2, 3, 4, 5], from: "08:00", to: "14:00" };
const pkgs = (n: number) => Array.from({ length: n }, (_, i) => `com.example.app${i}`);
const patch = (stored: Parameters<typeof patchSchedule>[0], v: ScheduleChange) => {
  const r = patchSchedule(stored, v);
  if (!r.ok) throw new Error(JSON.stringify(r.errors));
  return r.patch;
};

describe("parseSlots", () => {
  it("keeps valid slots, normalising days", () => {
    expect(parseSlot({ kind: "school", days: [5, 1, 1, 3], from: "08:00", to: "14:00" })).toEqual({ kind: "school", days: [1, 3, 5], from: "08:00", to: "14:00" });
    expect(parseSlots({ slots: [bedtime, school] })).toEqual([bedtime, school]);
  });

  it("ignores invalid slots: unknown kind, bad time, no days", () => {
    expect(parseSlots({ slots: [
      { ...bedtime, kind: "party" }, { ...bedtime, from: "24:00" }, { ...bedtime, to: "6:00" }, { ...bedtime, days: [] },
      { ...bedtime, to: bedtime.from },
      { ...bedtime, days: [0, 8, "1"] }, { ...bedtime, days: "1" }, null, "x", school,
    ] })).toEqual([school]);
    for (const m of [null, {}, { slots: "x" }, [], 3]) expect(parseSlots(m)).toEqual([]);
  });

  it("reads at most 50 slots", () => {
    expect(parseSlots({ slots: Array(60).fill(school) })).toHaveLength(MAX_SLOTS);
  });

  it("knows when a slot runs past midnight", () => {
    expect(pastMidnight(bedtime)).toBe(true);
    expect(pastMidnight(school)).toBe(false);
  });
});

describe("parseCategories and parseCaps", () => {
  it("keeps non-fun categories for usable packages only", () => {
    expect(parseCategories({
      "com.whatsapp": "always", "org.khanacademy.android": "study", "com.zhiliaoapp.musically": "blocked",
      "com.fun": "fun", "com.odd": "maybe", "bad name": "blocked", "org.novrin.kids": "blocked",
    })).toEqual({ "com.whatsapp": "always", "org.khanacademy.android": "study", "com.zhiliaoapp.musically": "blocked" });
    expect(parseCategories(null)).toEqual({});
    expect(Object.keys(parseCategories(Object.fromEntries(pkgs(600).map((p) => [p, "blocked"]))))).toHaveLength(MAX_CATEGORY_ENTRIES);
  });

  it("reads a missing or invalid cap as no limit (null)", () => {
    expect(NO_CAPS).toEqual({ fun_school_day: null, fun_weekend: null });
    expect(parseCaps(null)).toEqual(NO_CAPS);
    expect(parseCaps({})).toEqual(NO_CAPS);
    expect(parseCaps({ fun_school_day: 30, fun_weekend: 0 })).toEqual({ fun_school_day: 30, fun_weekend: 0 });
    expect(parseCaps({ fun_school_day: 30 })).toEqual({ fun_school_day: 30, fun_weekend: null });
    expect(parseCaps({ fun_school_day: 721, fun_weekend: 1.5 })).toEqual(NO_CAPS);
    expect(parseCaps({ fun_school_day: "30", fun_weekend: -1 })).toEqual(NO_CAPS);
  });
});

describe("parseScheduleForm", () => {
  it("reads fun time minutes 0 to 720", () => {
    expect(parseScheduleForm(form({ change: "caps", fun_school_day: "45", fun_weekend: "720" })))
      .toEqual({ ok: true, value: { change: "caps", caps: { fun_school_day: 45, fun_weekend: 720 } } });
    for (const bad of ["721", "-1", "1.5", "abc"]) {
      const r = parseScheduleForm(form({ change: "caps", fun_school_day: bad, fun_weekend: "60" }));
      expect(r.ok ? null : r.errors.fun_school_day).toMatch(/0 to 720/);
    }
  });

  it("reads an empty fun time field as no limit", () => {
    expect(parseScheduleForm(form({ change: "caps", fun_school_day: "", fun_weekend: " " })))
      .toEqual({ ok: true, value: { change: "caps", caps: NO_CAPS } });
    expect(parseScheduleForm(form({ change: "caps", fun_school_day: "0", fun_weekend: "" })))
      .toEqual({ ok: true, value: { change: "caps", caps: { fun_school_day: 0, fun_weekend: null } } });
    expect(parseScheduleForm(form({ change: "caps" }))).toEqual({ ok: true, value: { change: "caps", caps: NO_CAPS } });
  });

  it("reads a slot and rejects bad times, no days, bad days and unknown kinds", () => {
    expect(parseScheduleForm(form({ change: "add_slot", kind: "bedtime", days: ["7"], from: "21:00", to: "06:00" })))
      .toEqual({ ok: true, value: { change: "add_slot", slot: bedtime } });
    const errs = (o: Record<string, string | string[]>) => {
      const r = parseScheduleForm(form({ change: "add_slot", kind: "school", days: ["1"], from: "08:00", to: "14:00", ...o }));
      return r.ok ? {} : r.errors;
    };
    expect(errs({ from: "8:00" }).time).toBeTruthy();
    expect(errs({ to: "24:00" }).time).toBeTruthy();
    expect(errs({ to: "08:00" }).time).toMatch(/different/);
    expect(errs({ days: [] }).days).toMatch(/at least one day/);
    expect(errs({ days: ["0"] }).days).toBeTruthy();
    expect(errs({ kind: "party" }).kind).toBeTruthy();
  });

  it("reads a category and refuses bad package names and Novrin Kids", () => {
    expect(parseScheduleForm(form({ change: "category", package: "com.whatsapp", category: "always" })))
      .toEqual({ ok: true, value: { change: "category", package: "com.whatsapp", category: "always" } });
    const r1 = parseScheduleForm(form({ change: "category", package: "org.novrin.kids", category: "blocked" }));
    expect(r1.ok ? "" : r1.errors.package).toMatch(/Novrin Kids/);
    const r2 = parseScheduleForm(form({ change: "category", package: "tik tok", category: "blocked" }));
    expect(r2.ok ? "" : r2.errors.package).toBeTruthy();
    const r3 = parseScheduleForm(form({ change: "category", package: "com.whatsapp", category: "sometimes" }));
    expect(r3.ok ? "" : r3.errors.category).toBeTruthy();
    expect(parseScheduleForm(form({ change: "other" })).ok).toBe(false);
  });
});

describe("patchSchedule", () => {
  const stored = {
    modes: { slots: [school], future: 1 },
    app_categories: { "com.whatsapp": "always", "program.exe": "blocked" },
    daily_caps: { fun_school_day: 30, fun_weekend: 90, other: true },
  };

  it("sets exactly one column, keeping its other stored keys", () => {
    expect(patch(stored, { change: "caps", caps: { fun_school_day: 45, fun_weekend: 120 } }))
      .toEqual({ daily_caps: { fun_school_day: 45, fun_weekend: 120, other: true } });
    expect(patch(stored, { change: "add_slot", slot: bedtime })).toEqual({ modes: { slots: [school, bedtime], future: 1 } });
    expect(patch(stored, { change: "category", package: "com.zhiliaoapp.musically", category: "blocked" }))
      .toEqual({ app_categories: { "com.whatsapp": "always", "program.exe": "blocked", "com.zhiliaoapp.musically": "blocked" } });
  });

  it("starts from nothing when the child has no rules yet", () => {
    expect(patch(null, { change: "add_slot", slot: bedtime })).toEqual({ modes: { slots: [bedtime] } });
    expect(patch(null, { change: "caps", caps: { fun_school_day: 60, fun_weekend: 120 } }))
      .toEqual({ daily_caps: { fun_school_day: 60, fun_weekend: 120 } });
    expect(patch(null, { change: "caps", caps: NO_CAPS })).toEqual({ daily_caps: {} });
  });

  it("removes a cap set to no limit, keeping the other keys", () => {
    expect(patch(stored, { change: "caps", caps: { fun_school_day: null, fun_weekend: 45 } }))
      .toEqual({ daily_caps: { fun_weekend: 45, other: true } });
    expect(patch(stored, { change: "caps", caps: NO_CAPS })).toEqual({ daily_caps: { other: true } });
  });

  it("removes the matching slot only", () => {
    expect(patch({ modes: { slots: [bedtime, school, bedtime] } }, { change: "remove_slot", slot: bedtime })).toEqual({ modes: { slots: [school, bedtime] } });
    expect(patch({ modes: { slots: [school] } }, { change: "remove_slot", slot: bedtime })).toEqual({ modes: { slots: [school] } });
  });

  it("stores Fun as no entry", () => {
    expect(patch(stored, { change: "category", package: "com.whatsapp", category: "fun" })).toEqual({ app_categories: { "program.exe": "blocked" } });
  });

  it("refuses a 51st slot and a 501st category, but allows changing an existing one", () => {
    expect(patchSchedule({ modes: { slots: Array(MAX_SLOTS).fill(school) } }, { change: "add_slot", slot: bedtime }).ok).toBe(false);
    const full = { app_categories: Object.fromEntries(pkgs(MAX_CATEGORY_ENTRIES).map((p) => [p, "blocked"])) };
    expect(patchSchedule(full, { change: "category", package: "com.new.app", category: "blocked" }).ok).toBe(false);
    expect(patchSchedule(full, { change: "category", package: "com.example.app0", category: "study" }).ok).toBe(true);
    expect(patchSchedule(full, { change: "category", package: "com.new.app", category: "fun" }).ok).toBe(true);
  });
});

describe("categoryRows", () => {
  it("merges reported apps like Phone controls, adds set apps not installed, and hides unset system apps", () => {
    const rows = categoryRows([
      { package: "com.whatsapp", label: "WhatsApp", system: false },
      { package: "com.whatsapp", label: "", system: false },
      { package: "org.novrin.kids", label: "Novrin Kids", system: false },
      { package: "com.android.settings", label: "Settings", system: true },
      { package: "com.android.calculator2", label: "Calculator", system: true },
    ], { "com.android.calculator2": "study", "com.zhiliaoapp.musically": "blocked" });
    expect(rows.map((r) => [r.package, r.category, r.installed])).toEqual([
      ["com.android.calculator2", "study", true], ["com.zhiliaoapp.musically", "blocked", false],
      ["com.android.settings", "fun", true], ["com.whatsapp", "fun", true],
    ]);
    expect(rows.filter((r) => isCategoryShown(r, false)).map((r) => r.package)).toEqual(["com.android.calculator2", "com.zhiliaoapp.musically", "com.whatsapp"]);
    expect(rows.filter((r) => isCategoryShown(r, true))).toHaveLength(4);
  });
});
