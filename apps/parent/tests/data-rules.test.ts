import { describe, expect, it } from "vitest";
import { dayLimit, formatMb, lagosDate, parseDataRuleForm, planRuleSave, usageByApp, type DataRuleValue, type StoredRule } from "@/lib/data-rules";

const form = (o: Record<string, string>) => { const f = new FormData(); Object.entries(o).forEach(([k, v]) => f.append(k, v)); return f; };
const rule = (o: Partial<DataRuleValue> & Pick<DataRuleValue, "kind">): DataRuleValue =>
  ({ network: "mobile", app: null, on_date: null, weekday: null, limit_mb: null, time_window: null, ...o });
const stored = (id: string, o: Partial<DataRuleValue> & Pick<DataRuleValue, "kind">): StoredRule => ({ id, ...rule(o) });

describe("parseDataRuleForm", () => {
  it("accepts a daily limit and stores only its fields (network defaults to mobile)", () => {
    expect(parseDataRuleForm(form({ kind: "daily", limit_mb: "200", app: "ignored", on_date: "2026-12-25" })))
      .toEqual({ ok: true, value: rule({ kind: "daily", limit_mb: 200 }) });
  });

  it("accepts MB from 0 to 100000 and rejects anything else", () => {
    expect(parseDataRuleForm(form({ kind: "weekly", limit_mb: "0" })).ok).toBe(true);
    expect(parseDataRuleForm(form({ kind: "monthly", limit_mb: "100000" })).ok).toBe(true);
    for (const mb of ["100001", "-1", "1.5", "", "ten"]) {
      const r = parseDataRuleForm(form({ kind: "daily", limit_mb: mb }));
      expect(!r.ok && r.errors.limit_mb, mb).toBeTruthy();
    }
  });

  it("checks the date, weekday and app of keyed limits", () => {
    expect(parseDataRuleForm(form({ kind: "date", on_date: "2026-12-25", limit_mb: "500", network: "wifi" })))
      .toEqual({ ok: true, value: rule({ kind: "date", network: "wifi", on_date: "2026-12-25", limit_mb: 500 }) });
    expect(parseDataRuleForm(form({ kind: "date", on_date: "2026-02-30", limit_mb: "5" })).ok).toBe(false);
    expect(parseDataRuleForm(form({ kind: "weekday", weekday: "7", limit_mb: "5" }))).toEqual({ ok: true, value: rule({ kind: "weekday", weekday: 7, limit_mb: 5 }) });
    expect(parseDataRuleForm(form({ kind: "weekday", weekday: "8", limit_mb: "5" })).ok).toBe(false);
    expect(parseDataRuleForm(form({ kind: "weekday", weekday: "0", limit_mb: "5" })).ok).toBe(false);
    expect(parseDataRuleForm(form({ kind: "per_app", app: "com.whatsapp", limit_mb: "30" }))).toEqual({ ok: true, value: rule({ kind: "per_app", app: "com.whatsapp", limit_mb: 30 }) });
    expect(parseDataRuleForm(form({ kind: "per_app", app: "", limit_mb: "30" })).ok).toBe(false);
  });

  it("strict mode entries need an app and no MB", () => {
    expect(parseDataRuleForm(form({ kind: "strict_allow", app: "org.khanacademy" }))).toEqual({ ok: true, value: rule({ kind: "strict_allow", app: "org.khanacademy" }) });
    expect(parseDataRuleForm(form({ kind: "strict_allow", app: "two words" })).ok).toBe(false);
  });

  it("time windows need HH:MM with from before to", () => {
    expect(parseDataRuleForm(form({ kind: "window", from: "16:00", to: "19:30" }))).toEqual({ ok: true, value: rule({ kind: "window", time_window: { from: "16:00", to: "19:30" } }) });
    for (const [from, to] of [["19:00", "16:00"], ["16:00", "16:00"], ["4:00", "19:00"], ["24:00", "23:00"], ["16:60", "18:00"], ["", "18:00"]]) {
      const r = parseDataRuleForm(form({ kind: "window", from, to }));
      expect(!r.ok && r.errors.window, `${from}-${to}`).toBeTruthy();
    }
  });

  it("rejects an unknown kind or network", () => {
    expect(parseDataRuleForm(form({ kind: "hourly", limit_mb: "5" })).ok).toBe(false);
    const r = parseDataRuleForm(form({ kind: "daily", limit_mb: "5", network: "satellite" }));
    expect(!r.ok && r.errors.network).toBeTruthy();
  });
});

describe("planRuleSave", () => {
  const existing = [
    stored("d1", { kind: "daily", limit_mb: 100 }),
    stored("d2", { kind: "daily", network: "wifi", limit_mb: 900 }),
    stored("t1", { kind: "date", on_date: "2026-12-25", limit_mb: 500 }),
    stored("w1", { kind: "weekday", weekday: 6, limit_mb: 300 }),
    stored("a1", { kind: "per_app", app: "com.whatsapp", limit_mb: 30 }),
    stored("s1", { kind: "strict_allow", app: "com.whatsapp" }),
    stored("x1", { kind: "window", time_window: { from: "16:00", to: "19:00" } }),
  ];

  it("replaces the one daily/weekly/monthly row per network", () => {
    expect(planRuleSave(existing, rule({ kind: "daily", limit_mb: 150 }))).toEqual({ updateId: "d1", deleteIds: [] });
    expect(planRuleSave(existing, rule({ kind: "daily", network: "wifi", limit_mb: 1 }))).toEqual({ updateId: "d2", deleteIds: [] });
    expect(planRuleSave(existing, rule({ kind: "weekly", limit_mb: 1 }))).toEqual({ updateId: null, deleteIds: [] });
  });

  it("keeps dates, weekdays and apps unique", () => {
    expect(planRuleSave(existing, rule({ kind: "date", on_date: "2026-12-25", limit_mb: 1 })).updateId).toBe("t1");
    expect(planRuleSave(existing, rule({ kind: "date", on_date: "2026-12-26", limit_mb: 1 })).updateId).toBeNull();
    expect(planRuleSave(existing, rule({ kind: "weekday", weekday: 6, limit_mb: 1 })).updateId).toBe("w1");
    expect(planRuleSave(existing, rule({ kind: "weekday", weekday: 7, limit_mb: 1 })).updateId).toBeNull();
    expect(planRuleSave(existing, rule({ kind: "per_app", app: "com.whatsapp", limit_mb: 1 })).updateId).toBe("a1");
    expect(planRuleSave(existing, rule({ kind: "strict_allow", app: "com.whatsapp" })).updateId).toBe("s1");
    expect(planRuleSave(existing, rule({ kind: "strict_allow", app: "org.khanacademy" })).updateId).toBeNull();
  });

  it("allows several windows but not an identical one", () => {
    expect(planRuleSave(existing, rule({ kind: "window", time_window: { from: "16:00", to: "19:00" } })).updateId).toBe("x1");
    expect(planRuleSave(existing, rule({ kind: "window", time_window: { from: "06:00", to: "07:00" } })).updateId).toBeNull();
  });

  it("deletes extra duplicates already stored", () => {
    const dup = [stored("a", { kind: "monthly", limit_mb: 1 }), stored("b", { kind: "monthly", limit_mb: 2 }), stored("c", { kind: "monthly", limit_mb: 3 })];
    expect(planRuleSave(dup, rule({ kind: "monthly", limit_mb: 4 }))).toEqual({ updateId: "a", deleteIds: ["b", "c"] });
  });
});

describe("usage and today's limit", () => {
  it("sums bytes per app across devices in MB of 1,000,000 bytes, biggest first", () => {
    expect(usageByApp([
      { app: "com.whatsapp", bytes: 1_500_000 }, { app: "org.khan", bytes: 9_000_000 }, { app: "com.whatsapp", bytes: 500_000 },
    ])).toEqual([{ app: "org.khan", mb: 9 }, { app: "com.whatsapp", mb: 2 }]);
    expect(formatMb(12.345)).toBe("12.3 MB");
  });

  it("uses the Lagos calendar day", () => {
    expect(lagosDate(new Date("2026-12-13T23:30:00Z"))).toBe("2026-12-14"); // 00:30 in Lagos
    expect(lagosDate(new Date("2026-12-13T22:59:00Z"))).toBe("2026-12-13");
  });

  it("picks the date override, then the weekday, then the daily limit", () => {
    const rules = [rule({ kind: "daily", limit_mb: 100 }), rule({ kind: "weekday", weekday: 6, limit_mb: 300 }), rule({ kind: "date", on_date: "2026-12-25", limit_mb: 500 })];
    expect(dayLimit(rules, "2026-12-25")).toEqual({ limit_mb: 500, source: "date" });
    expect(dayLimit(rules, "2026-12-12")).toEqual({ limit_mb: 300, source: "weekday" }); // a Saturday
    expect(dayLimit(rules, "2026-12-14")).toEqual({ limit_mb: 100, source: "daily" });
    expect(dayLimit([], "2026-12-14")).toBeNull();
  });
});
