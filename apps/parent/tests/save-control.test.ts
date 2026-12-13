import { beforeEach, describe, expect, it, vi } from "vitest";

// saveControl is a server action: stand in for redirect, the session, the database and the device commands.
const redirect = vi.fn((url: string) => { throw new Error(`REDIRECT ${url}`); });
vi.mock("next/navigation", () => ({ redirect: (u: string) => redirect(u) }));
const issue = vi.fn(async () => true);
vi.mock("@/lib/issue-command", () => ({ issueToActiveDevices: (...a: unknown[]) => issue(...(a as [])) }));
const CHILD = "123e4567-e89b-12d3-a456-426614174000";
let stored: { device_controls: unknown } | null;
const upserts: { row: { child_id: string; device_controls: Record<string, unknown> }; opts: unknown }[] = [];
const supabase = {
  from: (t: string) => {
    if (t !== "rule_set") throw new Error(`unexpected table ${t}`);
    const q = { select: () => q, eq: () => q, maybeSingle: async () => ({ data: stored, error: null }) };
    return { ...q, upsert: async (row: (typeof upserts)[number]["row"], opts: unknown) => { upserts.push({ row, opts }); return { error: null }; } };
  },
};
vi.mock("@/lib/dal", () => ({ requireParent: async () => ({ supabase, parent: { id: "p1" } }) }));

const { saveControl } = await import("@/app/(app)/controls/actions");
const form = (o: Record<string, string>) => { const f = new FormData(); Object.entries(o).forEach(([k, v]) => f.append(k, v)); return f; };
const save = (o: Record<string, string>) => saveControl(CHILD, {}, form(o));

describe("saveControl", () => {
  beforeEach(() => { upserts.length = 0; redirect.mockClear(); issue.mockClear(); stored = null; });

  it("changes only the saved key, keeps every other stored key, and tells the devices", async () => {
    stored = { device_controls: { installs: "store", camera: false, apps: { "com.whatsapp": "off" }, protected_apps: ["com.whatsapp"], future_key: 1 } };
    await expect(save({ control: "safe_browsing", value: "true" })).rejects.toThrow(`REDIRECT /controls?child=${CHILD}&notice=saved`);
    expect(upserts).toHaveLength(1);
    expect(upserts[0].row).toEqual({
      child_id: CHILD,
      device_controls: { installs: "store", camera: false, apps: { "com.whatsapp": "off" }, protected_apps: ["com.whatsapp"], future_key: 1, safe_browsing: true },
    });
    expect(upserts[0].opts).toEqual({ onConflict: "child_id" });
    expect(issue).toHaveBeenCalledWith(supabase, [CHILD], "apply_rules", {});
  });

  it("an app change keeps the other apps and settings", async () => {
    stored = { device_controls: { camera: false, apps: { "com.whatsapp": "off" } } };
    await expect(save({ control: "app", package: "com.zhiliaoapp.musically", state: "banned", protect: "on", system: "1" }))
      .rejects.toThrow(`REDIRECT /controls?child=${CHILD}&system=1&notice=saved`);
    expect(upserts[0].row.device_controls).toEqual({
      camera: false, apps: { "com.whatsapp": "off", "com.zhiliaoapp.musically": "banned" }, protected_apps: ["com.zhiliaoapp.musically"],
    });
  });

  it("creates the child's rules when none exist yet", async () => {
    await expect(save({ control: "installs", value: "all" })).rejects.toThrow("REDIRECT");
    expect(upserts[0].row).toEqual({ child_id: CHILD, device_controls: { installs: "all" } });
  });

  it("says the devices will catch up when they could not be told", async () => {
    issue.mockResolvedValueOnce(false);
    await expect(save({ control: "camera", value: "false" })).rejects.toThrow("notice=saved_offline");
  });

  it("refuses to pause, ban or protect Novrin Kids without saving", async () => {
    for (const o of [{ control: "ban" }, { control: "app", state: "off" }, { control: "app", state: "on", protect: "on" }] as Record<string, string>[]) {
      const r = await save({ ...o, package: "org.novrin.kids" });
      expect(r.errors?.package).toMatch(/Novrin Kids always stays on/);
    }
    expect(upserts).toHaveLength(0);
    expect(issue).not.toHaveBeenCalled();
    expect(redirect).not.toHaveBeenCalled();
  });

  it("refuses a bad package name or child id without saving", async () => {
    expect((await save({ control: "ban", package: "tik tok" })).errors?.package).toBeTruthy();
    expect((await saveControl("nope", {}, form({ control: "camera", value: "true" }))).errors?.form).toBeTruthy();
    expect(upserts).toHaveLength(0);
  });
});
