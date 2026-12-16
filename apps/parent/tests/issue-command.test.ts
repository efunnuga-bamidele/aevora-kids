import { beforeEach, describe, expect, it, vi } from "vitest";
import { issueToActiveDevicesExcept } from "@/lib/issue-command";

// Only the Supabase client is stood in for: the device list, the command key and the command insert.
const inserts: string[] = [];
let devices: { id: string }[];
const failing = new Set<string>();
const supabase = {
  from: (t: string) => {
    if (t === "device") {
      const q = { select: () => q, in: () => q, eq: async () => ({ data: devices, error: null }) };
      return q;
    }
    if (t === "device_secret") {
      let id = "";
      const q = { select: () => q, eq: (_: string, v: string) => ((id = v), q), maybeSingle: async () => ({ data: failing.has(id) ? null : { command_key: `\\x${"00".repeat(32)}` }, error: null }) };
      return q;
    }
    return { insert: async (row: { device_id: string }) => { inserts.push(row.device_id); return { error: null }; } };
  },
} as never;

describe("issueToActiveDevicesExcept", () => {
  beforeEach(() => { inserts.length = 0; failing.clear(); devices = [{ id: "d1" }, { id: "d2" }, { id: "d3" }]; });

  it("sends nothing to the devices in skip, and lists only the ones it sent to", async () => {
    const r = await issueToActiveDevicesExcept(supabase, ["c1"], "bonus", { minutes: 30 }, ["d1"]);
    expect(inserts.sort()).toEqual(["d2", "d3"]);
    expect(r).toEqual({ ok: true, sent: ["d2", "d3"] });
  });

  it("is not ok when one fails, and sent lists exactly the ones that got it this call", async () => {
    failing.add("d2");
    const r = await issueToActiveDevicesExcept(supabase, ["c1"], "bonus", { minutes: 30 }, ["d1"]);
    expect(r).toEqual({ ok: false, sent: ["d3"] });
    expect(inserts).toEqual(["d3"]);
  });
});
