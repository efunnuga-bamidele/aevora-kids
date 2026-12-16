import { describe, expect, it } from "vitest";
import { approvalCommand, describeDetail, kindLabel, parseDecision, sentTo, timeAgo } from "@/lib/requests";
import { issueCommand, issueToActiveDevices, issueToActiveDevicesExcept } from "@/lib/issue-command";
import { commandSignature } from "../../../shared/reference/rules.mjs";
import { changed, noticeFor } from "@/lib/notices";

const form = (o: Record<string, string>) => { const f = new FormData(); Object.entries(o).forEach(([k, v]) => f.append(k, v)); return f; };
const ID = "123e4567-e89b-12d3-a456-426614174000";

describe("approvalCommand", () => {
  it("more_time issues a bonus of detail.minutes, default 30", () => {
    expect(approvalCommand("more_time", { minutes: 45 })).toEqual({ kind: "bonus", input: { minutes: 45 } });
    expect(approvalCommand("more_time", {})).toEqual({ kind: "bonus", input: { minutes: 30 } });
    expect(approvalCommand("more_time", null)).toEqual({ kind: "bonus", input: { minutes: 30 } });
    expect(approvalCommand("more_time", { minutes: "20" })).toEqual({ kind: "bonus", input: { minutes: 20 } });
  });

  it("more_data issues data add of detail.mb, default 50", () => {
    expect(approvalCommand("more_data", { mb: 100 })).toEqual({ kind: "data", input: { mode: "add", mb: 100 } });
    expect(approvalCommand("more_data", { mb: "lots" })).toEqual({ kind: "data", input: { mode: "add", mb: 50 } });
  });

  it("keeps amounts inside what a device accepts", () => {
    expect(approvalCommand("more_time", { minutes: 600 })?.input).toEqual({ minutes: 240 });
    expect(approvalCommand("more_time", { minutes: 0 })?.input).toEqual({ minutes: 1 });
    expect(approvalCommand("more_data", { mb: 5000 })?.input).toEqual({ mode: "add", mb: 2048 });
  });

  it("other kinds need no command", () => {
    for (const k of ["install_app", "skip_topic", "reply_whatsapp"]) expect(approvalCommand(k, {})).toBeNull();
  });
});

describe("request wording", () => {
  it("names kinds in plain words", () => {
    expect(kindLabel("more_time")).toBe("More screen time");
    expect(kindLabel("reply_whatsapp")).toBe("Reply on WhatsApp");
  });

  it("describes the detail", () => {
    expect(describeDetail("more_time", { minutes: 20, reason: "Finished my maths" })).toBe("20 minutes · “Finished my maths”");
    expect(describeDetail("more_data", {})).toBe("50 MB");
    // Shows what the device will actually get, not the raw ask.
    expect(describeDetail("more_time", { minutes: 500 })).toBe("240 minutes");
    expect(describeDetail("more_data", { mb: 9000 })).toBe("2048 MB");
    expect(describeDetail("install_app", { app_name: "Duolingo" })).toBe("Duolingo");
    expect(describeDetail("skip_topic", { topic_title: "Fractions" })).toBe("Fractions");
    expect(describeDetail("reply_whatsapp", { contact: "Aunty Bisi" })).toBe("to Aunty Bisi");
  });

  it("never shows the devices an approval already reached, and they do not change the command", () => {
    const d = { minutes: 20, reason: "Finished my maths", sent_to: ["dev-a1", "dev-b2"] };
    expect(describeDetail("more_time", d)).toBe("20 minutes · “Finished my maths”");
    expect(approvalCommand("more_time", d)).toEqual(approvalCommand("more_time", { minutes: 20 }));
    expect(describeDetail("skip_topic", { sent_to: ["dev-a1"] })).toBe("");
    expect(sentTo({ sent_to: ["d1", 3, null, "d2"] })).toEqual(["d1", "d2"]);
    expect(sentTo({ sent_to: "d1" })).toEqual([]);
    expect(sentTo(null)).toEqual([]);
  });

  it("says how long ago", () => {
    const now = new Date("2026-12-13T12:00:00Z");
    expect(timeAgo("2026-12-13T11:59:30Z", now)).toBe("just now");
    expect(timeAgo("2026-12-13T11:55:00Z", now)).toBe("5 min ago");
    expect(timeAgo("2026-12-13T09:00:00Z", now)).toBe("3 h ago");
    expect(timeAgo("2026-12-12T11:00:00Z", now)).toBe("1 day ago");
    expect(timeAgo("2026-12-10T12:00:00Z", now)).toBe("3 days ago");
  });
});

describe("parseDecision", () => {
  it("accepts a request id with approve or deny", () => {
    expect(parseDecision(form({ id: ID, decision: "approve" }))).toEqual({ id: ID, status: "approved" });
    expect(parseDecision(form({ id: ID, decision: "deny" }))).toEqual({ id: ID, status: "denied" });
  });
  it("rejects anything else", () => {
    expect(parseDecision(form({ id: ID, decision: "approved" }))).toBeNull();
    expect(parseDecision(form({ id: "1 or 1=1", decision: "approve" }))).toBeNull();
  });
});

describe("issueToActiveDevices", () => {
  // Minimal stand-in for the Supabase query builder: from(...).select(...).in(...).eq(...) resolves to `result`.
  const fake = (result: { data: { id: string }[] | null; error: unknown }) => {
    const calls: unknown[][] = [];
    const q = { select: (...a: unknown[]) => (calls.push(["select", ...a]), q), in: (...a: unknown[]) => (calls.push(["in", ...a]), q),
      eq: (...a: unknown[]) => (calls.push(["eq", ...a]), Promise.resolve(result)) };
    return { client: { from: (t: string) => (calls.push(["from", t]), q) } as never, calls };
  };

  it("asks only for active devices of the children, and reports failure without throwing", async () => {
    const { client, calls } = fake({ data: [{ id: "dev-1" }], error: null });
    await expect(issueToActiveDevices(client, ["c1"], "apply_rules", {})).resolves.toBe(false);
    // The device lookup comes first; the fake cannot serve the command-key lookup that follows, so issuing fails.
    expect(calls.slice(0, 4)).toEqual([["from", "device"], ["select", "id"], ["in", "child_id", ["c1"]], ["eq", "owner_status", "active"]]);
  });

  it("is fine with no active devices, and false when the lookup fails", async () => {
    await expect(issueToActiveDevices(fake({ data: [], error: null }).client, ["c1"], "bonus", { minutes: 30 })).resolves.toBe(true);
    await expect(issueToActiveDevices(fake({ data: null, error: { message: "x" } }).client, ["c1"], "bonus", { minutes: 30 })).resolves.toBe(false);
  });

  it("skips the devices it is told to, and tries only the rest", async () => {
    const { client, calls } = fake({ data: [{ id: "dev-1" }, { id: "dev-2" }], error: null });
    await expect(issueToActiveDevicesExcept(client, ["c1"], "bonus", { minutes: 30 }, ["dev-1"])).resolves.toEqual({ ok: false, sent: [] });
    expect(calls.filter((c) => c[0] === "eq" && c[1] === "device_id")).toEqual([["eq", "device_id", "dev-2"]]);
    const all = fake({ data: [{ id: "dev-1" }], error: null });
    await expect(issueToActiveDevicesExcept(all.client, ["c1"], "bonus", { minutes: 30 }, ["dev-1"])).resolves.toEqual({ ok: true, sent: [] });
  });
});

describe("notices", () => {
  it("maps codes to messages, with the offline wording", () => {
    expect(noticeFor(changed("approved", false))).toEqual({ text: "Approved — devices will be updated when connected.", error: false });
    expect(noticeFor(changed("saved", true))).toEqual({ text: "Saved.", error: false });
    expect(noticeFor("error")?.error).toBe(true);
    expect(noticeFor("constructor")).toBeNull();
    expect(noticeFor(undefined)).toBeNull();
  });
});

describe("issueCommand", () => {
  it("queues a command signed with the device's command key", async () => {
    const keyHex = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
    let inserted: Record<string, unknown> | undefined;
    const client = {
      from: (t: string) => t === "device_secret"
        ? { select: () => ({ eq: () => ({ maybeSingle: async () => ({ data: { command_key: "\\x" + keyHex }, error: null }) }) }) }
        : { insert: async (row: Record<string, unknown>) => { inserted = row; return { error: null }; } },
    } as never;
    await issueCommand(client, ID, "bonus", { minutes: 30 });
    expect(inserted).toMatchObject({ device_id: ID, kind: "bonus", payload: { minutes: 30 } });
    const expected = commandSignature(Buffer.from(keyHex, "hex"), inserted as never);
    expect(inserted!.signature).toBe(expected);
  });

  it("throws when the payload is out of range, so callers report it", async () => {
    await expect(issueCommand({} as never, ID, "bonus", { minutes: 999 })).rejects.toThrow();
  });
});
