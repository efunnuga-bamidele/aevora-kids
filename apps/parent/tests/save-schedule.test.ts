import { beforeEach, describe, expect, it, vi } from "vitest";

// saveSchedule and removeSlot are server actions: stand in for redirect, the session, the device commands and a
// rule_set table whose upsert behaves like PostgREST's (a new row takes defaults; an existing row changes only the
// columns sent).
const redirect = vi.fn((url: string) => { throw new Error(`REDIRECT ${url}`); });
vi.mock("next/navigation", () => ({ redirect: (u: string) => redirect(u) }));
const issue = vi.fn(async () => true);
vi.mock("@/lib/issue-command", () => ({ issueToActiveDevices: (...a: unknown[]) => issue(...(a as [])) }));
const CHILD = "123e4567-e89b-12d3-a456-426614174000";
type Row = Record<string, unknown>;
const DEFAULT_ROW = { modes: {}, app_categories: {}, daily_caps: {}, device_controls: {} };
let stored: Row | null;
const upserts: Row[] = [];
const supabase = {
  from: (t: string) => {
    if (t !== "rule_set") throw new Error(`unexpected table ${t}`);
    const q = { select: () => q, eq: () => q, maybeSingle: async () => ({ data: stored && structuredClone(stored), error: null }) };
    return {
      ...q,
      upsert: async (row: Row, opts: unknown) => {
        expect(opts).toEqual({ onConflict: "child_id" });
        upserts.push(row);
        stored = { ...(stored ?? { child_id: row.child_id, ...DEFAULT_ROW }), ...structuredClone(row) };
        return { error: null };
      },
    };
  },
};
vi.mock("@/lib/dal", () => ({ requireParent: async () => ({ supabase, parent: { id: "p1" } }) }));

const { saveSchedule, removeSlot } = await import("@/app/(app)/schedule/actions");
const form = (o: Record<string, string | string[]>) => {
  const f = new FormData();
  Object.entries(o).forEach(([k, v]) => (Array.isArray(v) ? v : [v]).forEach((x) => f.append(k, x)));
  return f;
};
const save = (o: Record<string, string | string[]>) => saveSchedule(CHILD, {}, form(o));
const school = { kind: "school", days: [1, 2, 3, 4, 5], from: "08:00", to: "14:00" };
const others = {
  app_categories: { "com.whatsapp": "always", "program.exe": "blocked" },
  daily_caps: { fun_school_day: 30, fun_weekend: 90 },
  device_controls: { camera: false, apps: { "com.whatsapp": "off" }, future_key: 1 },
};

describe("saveSchedule", () => {
  beforeEach(() => { upserts.length = 0; redirect.mockClear(); issue.mockClear(); stored = null; });

  it("saving a slot keeps the other slots, app categories, fun time and phone controls, and tells the devices", async () => {
    stored = { child_id: CHILD, modes: { slots: [school], future: 1 }, ...structuredClone(others) };
    await expect(save({ change: "add_slot", kind: "bedtime", days: ["7", "1"], from: "21:00", to: "06:00" }))
      .rejects.toThrow(`REDIRECT /schedule?child=${CHILD}&notice=saved`);
    expect(upserts).toHaveLength(1);
    expect(Object.keys(upserts[0]).sort()).toEqual(["child_id", "modes"]);
    expect(stored).toEqual({
      child_id: CHILD,
      modes: { slots: [school, { kind: "bedtime", days: [1, 7], from: "21:00", to: "06:00" }], future: 1 },
      ...others,
    });
    expect(issue).toHaveBeenCalledWith(supabase, [CHILD], "apply_rules", {});
  });

  it("creates the child's rules when none exist yet", async () => {
    await expect(save({ change: "caps", fun_school_day: "45", fun_weekend: "150" })).rejects.toThrow("notice=saved");
    expect(upserts).toEqual([{ child_id: CHILD, daily_caps: { fun_school_day: 45, fun_weekend: 150 } }]);
    expect(issue).toHaveBeenCalledWith(supabase, [CHILD], "apply_rules", {});
  });

  it("refuses an invalid slot without saving", async () => {
    stored = { child_id: CHILD, modes: { slots: [school] }, ...structuredClone(others) };
    const base = { change: "add_slot", kind: "bedtime", days: ["7"], from: "21:00", to: "06:00" };
    expect((await save({ ...base, from: "25:00" })).errors?.time).toBeTruthy();
    expect((await save({ ...base, to: "6pm" })).errors?.time).toBeTruthy();
    expect((await save({ ...base, days: [] })).errors?.days).toBeTruthy();
    expect((await save({ ...base, kind: "party" })).errors?.kind).toBeTruthy();
    expect(upserts).toHaveLength(0);
    expect(issue).not.toHaveBeenCalled();
    expect(redirect).not.toHaveBeenCalled();
  });

  it("setting an app to Fun removes its entry and keeps the rest", async () => {
    stored = { child_id: CHILD, modes: { slots: [school] }, ...structuredClone(others) };
    await expect(save({ change: "category", package: "com.whatsapp", category: "fun", system: "1" }))
      .rejects.toThrow(`REDIRECT /schedule?child=${CHILD}&system=1&notice=saved`);
    expect(upserts).toEqual([{ child_id: CHILD, app_categories: { "program.exe": "blocked" } }]);
    expect(stored).toEqual({ child_id: CHILD, modes: { slots: [school] }, ...others, app_categories: { "program.exe": "blocked" } });
    expect(issue).toHaveBeenCalledWith(supabase, [CHILD], "apply_rules", {});
  });

  it("refuses Novrin Kids and a bad child id without saving", async () => {
    expect((await save({ change: "category", package: "org.novrin.kids", category: "blocked" })).errors?.package).toMatch(/Novrin Kids/);
    expect((await saveSchedule("nope", {}, form({ change: "caps", fun_school_day: "1", fun_weekend: "1" }))).errors?.form).toBeTruthy();
    expect(upserts).toHaveLength(0);
  });

  it("says the devices will catch up when they could not be told", async () => {
    issue.mockResolvedValueOnce(false);
    await expect(save({ change: "caps", fun_school_day: "60", fun_weekend: "120" })).rejects.toThrow("notice=saved_offline");
  });
});

describe("removeSlot", () => {
  beforeEach(() => { upserts.length = 0; redirect.mockClear(); issue.mockClear(); stored = null; });

  it("removes the slot, keeps everything else and tells the devices", async () => {
    const bedtime = { kind: "bedtime", days: [7], from: "21:00", to: "06:00" };
    stored = { child_id: CHILD, modes: { slots: [school, bedtime] }, ...structuredClone(others) };
    await expect(removeSlot(CHILD, form({ change: "remove_slot", kind: "bedtime", days: ["7"], from: "21:00", to: "06:00" })))
      .rejects.toThrow(`REDIRECT /schedule?child=${CHILD}&notice=removed`);
    expect(stored).toEqual({ child_id: CHILD, modes: { slots: [school] }, ...others });
    expect(issue).toHaveBeenCalledWith(supabase, [CHILD], "apply_rules", {});
  });
});
