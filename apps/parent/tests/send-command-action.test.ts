import { beforeEach, describe, expect, it, vi } from "vitest";
import { signCommand } from "@/lib/commands";

// sendCommand is a server action: stand in for refresh and the session.
vi.mock("next/cache", () => ({ refresh: () => {} }));
vi.mock("next/navigation", () => ({ redirect: () => { throw new Error("redirect"); } }));
const KEY_HEX = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
let device: { owner_status: string; platform: string } | null;
const inserts: Record<string, unknown>[] = [];
const supabase = {
  from: (t: string) => {
    const single = async () => ({ data: t === "device" ? device : { command_key: `\\x${KEY_HEX}` }, error: null });
    const q = { select: () => q, eq: () => q, maybeSingle: single };
    return { ...q, insert: async (row: Record<string, unknown>) => { inserts.push(row); return { error: null }; } };
  },
};
vi.mock("@/lib/dal", () => ({ requireParent: async () => ({ supabase, parent: { id: "p1" } }) }));

const { sendCommand } = await import("@/app/(app)/devices/actions");
const ID = "123e4567-e89b-12d3-a456-426614174000";
const form = (o: Record<string, string>) => { const f = new FormData(); for (const [k, v] of Object.entries(o)) f.set(k, v); return f; };
const send = (o: Record<string, string>) => sendCommand({ seq: 0 }, form({ device_id: ID, ...o }));

describe("sendCommand setup_mode", () => {
  beforeEach(() => { inserts.length = 0; device = { owner_status: "active", platform: "android" }; });

  it("queues a signed setup_mode command for an active Android phone", async () => {
    const r = await send({ kind: "setup_mode", minutes: "60" });
    expect(r.error).toBeUndefined();
    expect(inserts).toHaveLength(1);
    const row = inserts[0] as { id: string; device_id: string; kind: string; payload: Record<string, string | number>; signature: string };
    expect(row.kind).toBe("setup_mode");
    expect(row.device_id).toBe(ID);
    expect(Object.keys(row.payload).sort()).toEqual(["expires_at", "minutes"]);
    expect(row.payload.minutes).toBe(60);
    expect(row.signature).toBe(signCommand(Buffer.from(KEY_HEX, "hex"), { id: row.id, device_id: ID, kind: "setup_mode", payload: row.payload }));
  });

  it("ends setup mode with minutes 0", async () => {
    expect((await send({ kind: "setup_mode", minutes: "0" })).error).toBeUndefined();
    expect((inserts[0] as { payload: { minutes: number } }).payload.minutes).toBe(0);
  });

  it("refuses a lost phone and a Windows laptop", async () => {
    device = { owner_status: "lost", platform: "android" };
    expect((await send({ kind: "setup_mode", minutes: "60" })).error).toMatch(/Android phone in use/);
    device = { owner_status: "active", platform: "windows" };
    expect((await send({ kind: "setup_mode", minutes: "60" })).error).toMatch(/Android phone in use/);
    expect(inserts).toHaveLength(0);
  });

  it("refuses minutes outside 0-240 without queuing", async () => {
    expect((await send({ kind: "setup_mode", minutes: "241" })).error).toMatch(/0 to 240/);
    expect(inserts).toHaveLength(0);
  });

  it("still lets other commands reach a lost phone", async () => {
    device = { owner_status: "lost", platform: "android" };
    expect((await send({ kind: "lock" })).error).toBeUndefined();
    expect(inserts).toHaveLength(1);
  });
});

describe("sendCommand release", () => {
  beforeEach(() => { inserts.length = 0; device = { owner_status: "active", platform: "android" }; });

  it("queues a signed release command carrying only expires_at for an active Android phone", async () => {
    const r = await send({ kind: "release", minutes: "60" });
    expect(r.error).toBeUndefined();
    expect(inserts).toHaveLength(1);
    const row = inserts[0] as { id: string; device_id: string; kind: string; payload: Record<string, string | number>; signature: string };
    expect(row.kind).toBe("release");
    expect(row.device_id).toBe(ID);
    expect(Object.keys(row.payload)).toEqual(["expires_at"]);
    expect(row.signature).toBe(signCommand(Buffer.from(KEY_HEX, "hex"), { id: row.id, device_id: ID, kind: "release", payload: row.payload }));
  });

  it("refuses a lost phone and a Windows laptop without queuing", async () => {
    device = { owner_status: "lost", platform: "android" };
    expect((await send({ kind: "release" })).error).toMatch(/only for an Android phone in use/);
    device = { owner_status: "active", platform: "windows" };
    expect((await send({ kind: "release" })).error).toMatch(/only for an Android phone in use/);
    device = { owner_status: "retired", platform: "android" };
    expect((await send({ kind: "release" })).error).toBeDefined();
    expect(inserts).toHaveLength(0);
  });
});

describe("sendCommand locate", () => {
  beforeEach(() => { inserts.length = 0; device = { owner_status: "active", platform: "android" }; });

  it("queues exactly one signed locate command, for that device only, with no fields besides expires_at", async () => {
    const r = await send({ kind: "locate", minutes: "5" });
    expect(r.error).toBeUndefined();
    expect(inserts).toHaveLength(1);
    const row = inserts[0] as { id: string; device_id: string; kind: string; payload: Record<string, string | number>; signature: string };
    expect(row.kind).toBe("locate");
    expect(row.device_id).toBe(ID);
    expect(Object.keys(row.payload)).toEqual(["expires_at"]);
    expect(row.signature).toBe(signCommand(Buffer.from(KEY_HEX, "hex"), { id: row.id, device_id: ID, kind: "locate", payload: row.payload }));
  });

  it("reaches a lost Android phone but refuses a Windows laptop", async () => {
    device = { owner_status: "lost", platform: "android" };
    expect((await send({ kind: "locate" })).error).toBeUndefined();
    device = { owner_status: "active", platform: "windows" };
    expect((await send({ kind: "locate" })).error).toMatch(/only for an Android phone/);
    expect(inserts).toHaveLength(1);
  });
});
