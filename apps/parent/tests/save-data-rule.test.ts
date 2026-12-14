import { beforeEach, describe, expect, it, vi } from "vitest";

// saveDataRule and removeDataRule are server actions: stand in for redirect, the session, the database and the
// device commands.
const redirect = vi.fn((url: string) => { throw new Error(`REDIRECT ${url}`); });
vi.mock("next/navigation", () => ({ redirect: (u: string) => redirect(u) }));
const issue = vi.fn(async () => true);
vi.mock("@/lib/issue-command", () => ({ issueToActiveDevices: (...a: unknown[]) => issue(...(a as [])) }));
const CHILD = "123e4567-e89b-12d3-a456-426614174000";
const RULE = "223e4567-e89b-12d3-a456-426614174000";

type Row = Record<string, unknown> & { id: string };
let rules: Row[];
let deviceApps: { device_id: string; package: string }[];
const writes: { op: string; table: string; arg?: unknown; filters: [string, unknown][] }[] = [];
const supabase = {
  from: (table: string) => {
    const filters: [string, unknown][] = [];
    const rows = (): unknown[] => {
      if (table === "data_rule") return rules.filter((r) => filters.every(([k, v]) => k === "child_id" || r[k] === v));
      if (table === "device") return [{ id: "d1" }];
      if (table === "device_app") return deviceApps.filter((a) => filters.some(([k, v]) => k === "device_id" && (v as string[]).includes(a.device_id)));
      throw new Error(`unexpected table ${table}`);
    };
    const q = {
      eq: (k: string, v: unknown) => { filters.push([k, v]); return q; },
      in: (k: string, v: unknown) => { filters.push([k, v]); return q; },
      then: (ok: (r: unknown) => void) => ok({ data: rows(), error: null }),
    };
    const write = (op: string, arg?: unknown) => {
      const w = { op, table, arg, filters };
      writes.push(w);
      return q;
    };
    return {
      select: () => q,
      insert: (arg: unknown) => write("insert", arg),
      update: (arg: unknown) => write("update", arg),
      delete: () => write("delete"),
    };
  },
};
vi.mock("@/lib/dal", () => ({ requireParent: async () => ({ supabase, parent: { id: "p1" } }) }));

const { saveDataRule, removeDataRule } = await import("@/app/(app)/data/actions");
const form = (o: Record<string, string>) => { const f = new FormData(); Object.entries(o).forEach(([k, v]) => f.append(k, v)); return f; };

describe("Data page actions", () => {
  beforeEach(() => {
    writes.length = 0; redirect.mockClear(); issue.mockClear();
    rules = [{ id: RULE, kind: "strict_allow", network: "mobile", app: "com.whatsapp" }];
    deviceApps = [{ device_id: "d1", package: "com.google.android.youtube" }, { device_id: "d2", package: "com.tiktok" }];
  });

  it("allowing an app adds exactly one strict_allow row and tells the phones", async () => {
    await expect(saveDataRule(CHILD, {}, form({ kind: "strict_allow", network: "mobile", app: "org.khanacademy", system: "1" })))
      .rejects.toThrow(`REDIRECT /data?child=${CHILD}&network=mobile&system=1&notice=saved`);
    expect(writes).toEqual([{
      op: "insert", table: "data_rule", filters: [],
      arg: { child_id: CHILD, kind: "strict_allow", network: "mobile", app: "org.khanacademy", on_date: null, weekday: null, limit_mb: null, time_window: null },
    }]);
    expect(issue).toHaveBeenCalledWith(supabase, [CHILD], "apply_rules", {});
  });

  it("allowing an app that is already allowed does not add a second row", async () => {
    await expect(saveDataRule(CHILD, {}, form({ kind: "strict_allow", network: "mobile", app: "com.whatsapp" }))).rejects.toThrow("REDIRECT");
    expect(writes.map((w) => [w.op, w.filters])).toEqual([["update", [["id", RULE], ["child_id", CHILD]]]]);
  });

  it("stopping an app removes exactly that one row and tells the phones", async () => {
    await expect(removeDataRule(form({ id: RULE, child_id: CHILD, network: "mobile" })))
      .rejects.toThrow(`REDIRECT /data?child=${CHILD}&network=mobile&notice=removed`);
    expect(writes).toEqual([{ op: "delete", table: "data_rule", arg: undefined, filters: [["id", RULE], ["child_id", CHILD]] }]);
    expect(issue).toHaveBeenCalledWith(supabase, [CHILD], "apply_rules", {});
  });

  it("a per-app limit accepts an app the child's phone reported, and refuses one it did not", async () => {
    await expect(saveDataRule(CHILD, {}, form({ kind: "per_app", network: "mobile", pick: "com.google.android.youtube", limit_mb: "40" })))
      .rejects.toThrow("notice=saved");
    expect(writes).toHaveLength(1);
    expect(writes[0].arg).toMatchObject({ kind: "per_app", app: "com.google.android.youtube", limit_mb: 40 });

    writes.length = 0;
    // com.tiktok is only on a phone that belongs to someone else (device d2), so it is not on this child's list.
    const r = await saveDataRule(CHILD, {}, form({ kind: "per_app", network: "mobile", pick: "com.tiktok", limit_mb: "40" }));
    expect(r.errors?.app).toMatch(/not on the phone's list/);
    expect(writes).toHaveLength(0);
    expect(issue).toHaveBeenCalledTimes(1);
  });
});
