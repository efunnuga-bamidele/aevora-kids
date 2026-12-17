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

  it("install_app approves the named app for 60 minutes, with its package only when it is a valid one", () => {
    expect(approvalCommand("install_app", { app_name: "Duolingo", package: "com.duolingo" }))
      .toEqual({ kind: "approve_install", input: { app_name: "Duolingo", minutes: 60, package: "com.duolingo" } });
    expect(approvalCommand("install_app", { app_name: " Duolingo " })).toEqual({ kind: "approve_install", input: { app_name: "Duolingo", minutes: 60 } });
    for (const pkg of ["duolingo", "1com.x", "com..x", "com.x;rm", "", 42, null, "a." + "b".repeat(254)])
      expect(approvalCommand("install_app", { app_name: "Duolingo", package: pkg })?.input).toStrictEqual({ app_name: "Duolingo", minutes: 60 });
  });

  it("install_app keeps the name inside what the phone accepts, and needs one", () => {
    expect(approvalCommand("install_app", { app_name: "Duo\nlingo\u007f" })?.input).toEqual({ app_name: "Duo lingo", minutes: 60 });
    expect((approvalCommand("install_app", { app_name: "a".repeat(150) })?.input as { app_name: string }).app_name).toHaveLength(100);
    // Never cuts an emoji in half.
    expect((approvalCommand("install_app", { app_name: "a".repeat(99) + "😀" })?.input as { app_name: string }).app_name).toBe("a".repeat(99));
    for (const d of [{}, { app_name: "  " }, { app_name: 7 }, { app: "Duolingo" }, null]) expect(approvalCommand("install_app", d)).toBeNull();
  });

  it("other kinds need no command", () => {
    for (const k of ["skip_topic", "reply_whatsapp"]) expect(approvalCommand(k, {})).toBeNull();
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
    expect(describeDetail("install_app", { app_name: "Duolingo", package: "com.duolingo" })).toBe("Duolingo");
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

describe("approve_install to Android phones only", () => {
  // A small in-memory Supabase: device rows filtered by eq/in, the shared vectors' command key, and captured inserts.
  const keyHex = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
  const devices = [
    { id: "dev-phone", child_id: "c1", owner_status: "active", platform: "android" },
    { id: "dev-laptop", child_id: "c1", owner_status: "active", platform: "windows" },
    { id: "dev-old-phone", child_id: "c1", owner_status: "removed", platform: "android" },
  ];
  const fakeDb = (rows: Record<string, string>[]) => {
    const inserted: Record<string, unknown>[] = [];
    const query = (filters: [string, unknown][]) => {
      const q = {
        in: (c: string, v: string[]) => query([...filters, [c, (x: string) => v.includes(x)]]),
        eq: (c: string, v: string) => query([...filters, [c, (x: string) => x === v]]),
        then: (resolve: (r: unknown) => void) =>
          resolve({ data: rows.filter((r) => filters.every(([c, f]) => (f as (x: string) => boolean)(r[c]))).map((r) => ({ id: r.id })), error: null }),
      };
      return q;
    };
    const client = {
      from: (t: string) => t === "device" ? { select: () => query([]) }
        : t === "device_secret" ? { select: () => ({ eq: () => ({ maybeSingle: async () => ({ data: { command_key: "\\x" + keyHex }, error: null }) }) }) }
        : { insert: async (row: Record<string, unknown>) => { inserted.push(row); return { error: null }; } },
    } as never;
    return { client, inserted };
  };
  const input = { app_name: "Duolingo", minutes: 60, package: "com.duolingo" };

  it("skips the Windows laptop and signs a command the phone's check accepts", async () => {
    const { client, inserted } = fakeDb(devices);
    await expect(issueToActiveDevicesExcept(client, ["c1"], "approve_install", input, [], "android")).resolves.toEqual({ ok: true, sent: ["dev-phone"] });
    expect(inserted.map((r) => r.device_id)).toEqual(["dev-phone"]);
    const cmd = inserted[0] as { id: string; device_id: string; kind: string; payload: Record<string, unknown>; signature: string };
    expect(cmd.kind).toBe("approve_install");
    expect(Object.keys(cmd.payload).sort()).toEqual(["app_name", "expires_at", "minutes", "package"]);
    expect(cmd.payload).toMatchObject(input);
    // The phone recomputes HMAC-SHA256 over the same canonical message (Commands.kt mirrors rules.mjs here).
    expect(cmd.signature).toBe(commandSignature(Buffer.from(keyHex, "hex"), cmd as never));
    expect(cmd.signature).not.toBe(commandSignature(Buffer.from(keyHex, "hex"), { ...cmd, payload: { ...cmd.payload, minutes: 240 } } as never));
  });

  it("says when the child has no active phone, and sends nothing", async () => {
    const { client, inserted } = fakeDb(devices.filter((d) => d.platform !== "android" || d.owner_status !== "active"));
    await expect(issueToActiveDevicesExcept(client, ["c1"], "approve_install", input, [], "android")).resolves.toEqual({ ok: true, sent: [], none: true });
    expect(inserted).toEqual([]);
  });

  it("refuses a payload the phone would refuse", async () => {
    const { client, inserted } = fakeDb(devices);
    await expect(issueToActiveDevicesExcept(client, ["c1"], "approve_install", { ...input, package: "duolingo" }, [], "android"))
      .resolves.toEqual({ ok: false, sent: [] });
    expect(inserted).toEqual([]);
  });
});

describe("notices", () => {
  it("maps codes to messages, with the offline wording", () => {
    expect(noticeFor(changed("approved", false))).toEqual({ text: "Approved — devices will be updated when connected.", error: false });
    expect(noticeFor(changed("saved", true))).toEqual({ text: "Saved.", error: false });
    expect(noticeFor("error")?.error).toBe(true);
    expect(noticeFor("approved_nothing_to_send")).toEqual({ text: "Approved, but there was nothing to send to the phone.", error: false });
    expect(noticeFor("approved_no_phone")).toEqual({ text: "Approved, but your child has no phone set up with Novrin to send it to.", error: false });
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
