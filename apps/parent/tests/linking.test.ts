import { beforeEach, describe, expect, it, vi } from "vitest";
import { OFFLINE_TEXT, enrolErrorText, expiresIn, reusablePendingDevice, windowsInstallLine, codeScreenVisible, singleFlight } from "@/lib/devices";
import { noticeFor } from "@/lib/notices";

// The enrolment server actions: stand in for redirect, refresh, the setup QR and the session.
const redirect = vi.fn((url: string, type?: string) => { throw new Error(`REDIRECT ${url} ${type}`); });
vi.mock("next/navigation", () => ({ RedirectType: { push: "push", replace: "replace" }, redirect: (u: string, t?: string) => redirect(u, t) }));
vi.mock("next/cache", () => ({ refresh: () => {} }));
vi.mock("@/lib/provisioning", () => ({ setupQrPayload: async () => undefined }));

type Res = { data: unknown; error: { message: string; code?: string } | null };
const CHILD = "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f";
const OLD = "11111111-1111-4111-8111-111111111111";
const NEW = "22222222-2222-4222-8222-222222222222";
let childRow: Res;
let deviceRows: Res;
let rpcs: Record<string, Res>;
let calls: string[];
const supabase = {
  from: (t: string) => ({
    select: () => {
      const res = t === "child" ? childRow : deviceRows;
      const q = { eq: () => q, maybeSingle: async () => res, then: (ok: (r: Res) => unknown) => Promise.resolve(res).then(ok) };
      return q;
    },
  }),
  rpc: async (name: string, args: unknown) => { calls.push(`${name} ${JSON.stringify(args)}`); return rpcs[name]; },
};
vi.mock("@/lib/dal", () => ({ requireParent: async () => ({ supabase, parent: { id: "p1" } }) }));

const { addDevice, enrolStatus } = await import("@/app/(app)/devices/actions");
const fd = (platform: string) => { const f = new FormData(); f.set("child_id", CHILD); f.set("platform", platform); return f; };
const dev = (id: string, o: Partial<{ platform: string; owner_status: string; auth_user_id: string | null; created_at: string }> = {}) =>
  ({ id, platform: "android", owner_status: "pending", auth_user_id: null, created_at: "2026-12-16T10:00:00Z", ...o });
const EXP = "2026-12-17T10:30:00Z";

describe("reusablePendingDevice", () => {
  it("picks the newest never-linked pending device of the same platform", () => {
    const rows = [dev("a"), dev("b", { created_at: "2026-12-17T09:00:00Z" }), dev("c", { created_at: "2026-12-17T11:00:00Z", platform: "windows" })];
    expect(reusablePendingDevice(rows, "android")).toBe("b");
    expect(reusablePendingDevice(rows, "windows")).toBe("c");
  });
  it("ignores active, lost, retired and already-linked devices", () => {
    const rows = [dev("a", { owner_status: "active" }), dev("b", { owner_status: "retired" }), dev("c", { auth_user_id: "u1" })];
    expect(reusablePendingDevice(rows, "android")).toBeNull();
    expect(reusablePendingDevice([], "android")).toBeNull();
  });
});

describe("expiresIn", () => {
  const at = Date.parse(EXP);
  it("counts whole minutes left", () => {
    expect(expiresIn(at, at - 30 * 60_000)).toBe("Expires in 30 min");
    expect(expiresIn(at, at - 29 * 60_000 - 59_000)).toBe("Expires in 29 min");
    expect(expiresIn(at, at - 60_000)).toBe("Expires in 1 min");
    expect(expiresIn(at, at - 59_000)).toBe("Expires in less than a minute");
  });
  it("is null once expired or when the time is unknown", () => {
    expect(expiresIn(at, at)).toBeNull();
    expect(expiresIn(at, at + 1)).toBeNull();
    expect(expiresIn(NaN, at)).toBeNull();
  });
});

describe("windowsInstallLine", () => {
  it("is the documented one-line installer with the code grouped and quoted", () => {
    expect(windowsInstallLine("tobi", "12345678"))
      .toBe('powershell -ExecutionPolicy Bypass -File .\\Install-NovrinKids.ps1 -ChildUser "tobi" -EnrolCode "1234 5678"');
  });
});

describe("enrolErrorText", () => {
  it("turns each known failure into a plain sentence that says what to do", () => {
    expect(enrolErrorText({ message: "not your child", code: "P0001" })).toMatch(/not in your family.*Refresh/);
    expect(enrolErrorText({ message: "device not found or already enrolled", code: "P0001" })).toMatch(/already set up.*Refresh/);
    expect(enrolErrorText({ message: "JWT expired", code: "PGRST301" })).toMatch(/signed out.*Sign in again/);
    expect(enrolErrorText({ message: "TypeError: fetch failed", code: "" })).toBe(OFFLINE_TEXT);
    expect(enrolErrorText(null)).toMatch(/try again/);
  });
  it("never passes database text through", () => {
    const raw = 'duplicate key value violates unique constraint "device_enrolment_code_hash_key"';
    expect(enrolErrorText({ message: raw, code: "23505" })).not.toMatch(/duplicate|constraint|key/);
  });
});

describe("addDevice", () => {
  beforeEach(() => {
    calls = [];
    childRow = { data: { name: "Ada" }, error: null };
    deviceRows = { data: [], error: null };
    rpcs = {
      create_enrolment_code: { data: [{ device_id: NEW, code: "12345678", expires_at: EXP }], error: null },
      renew_enrolment_code: { data: [{ code: "87654321", expires_at: EXP }], error: null },
    };
  });

  it("gives the waiting device a new code instead of adding a second one", async () => {
    deviceRows = { data: [dev(OLD)], error: null };
    const r = await addDevice({}, fd("android"));
    expect(calls).toEqual([`renew_enrolment_code {"p_device_id":"${OLD}"}`]);
    expect(r).toMatchObject({ deviceId: OLD, code: "87654321", platform: "android", childName: "Ada", reused: true });
  });

  it("adds a device when none of that kind is waiting", async () => {
    deviceRows = { data: [dev(OLD, { platform: "windows" }), dev("x", { owner_status: "active", auth_user_id: "u" })], error: null };
    const r = await addDevice({}, fd("android"));
    expect(calls).toEqual([`create_enrolment_code {"p_child_id":"${CHILD}","p_platform":"android"}`]);
    expect(r).toMatchObject({ deviceId: NEW, code: "12345678" });
    expect(r.reused).toBeUndefined();
  });

  it("adds a device when the waiting one was set up a moment ago", async () => {
    deviceRows = { data: [dev(OLD)], error: null };
    rpcs.renew_enrolment_code = { data: null, error: { message: "device not found or already enrolled", code: "P0001" } };
    const r = await addDevice({}, fd("android"));
    expect(calls.map((c) => c.split(" ")[0])).toEqual(["renew_enrolment_code", "create_enrolment_code"]);
    expect(r.deviceId).toBe(NEW);
  });

  it("reports other failures plainly and adds nothing", async () => {
    deviceRows = { data: [dev(OLD)], error: null };
    rpcs.renew_enrolment_code = { data: null, error: { message: "TypeError: fetch failed", code: "" } };
    expect(await addDevice({}, fd("android"))).toEqual({ error: OFFLINE_TEXT });
    expect(calls).toHaveLength(1);
  });

  it("explains a child that is not the parent's", async () => {
    rpcs.create_enrolment_code = { data: null, error: { message: "not your child", code: "P0001" } };
    expect((await addDevice({}, fd("windows"))).error).toMatch(/not in your family/);
    childRow = { data: null, error: null };
    expect((await addDevice({}, fd("windows"))).error).toMatch(/not in your family/);
  });

  it("explains a lookup that failed instead of showing database text", async () => {
    deviceRows = { data: null, error: { message: "JWT expired", code: "PGRST301" } };
    expect((await addDevice({}, fd("android"))).error).toMatch(/signed out/);
    expect(calls).toEqual([]);
  });
});

describe("enrolStatus", () => {
  it("is active once set up, gone once deleted, pending until then", async () => {
    deviceRows = { data: { owner_status: "active" }, error: null };
    expect(await enrolStatus(OLD)).toBe("active");
    deviceRows = { data: { owner_status: "pending" }, error: null };
    expect(await enrolStatus(OLD)).toBe("pending");
    deviceRows = { data: null, error: null };
    expect(await enrolStatus(OLD)).toBe("gone");
    deviceRows = { data: null, error: { message: "fetch failed" } };
    expect(await enrolStatus(OLD)).toBe("unknown");
    expect(await enrolStatus("nope")).toBe("unknown");
  });
});

describe("setup_cancelled notice", () => {
  it("tells the parent the code no longer works", () => expect(noticeFor("setup_cancelled")?.text).toMatch(/no longer works/));
});

describe("codeScreenVisible", () => {
  it("shows a code until that code is closed", () => {
    expect(codeScreenVisible(undefined, undefined)).toBe(false);
    expect(codeScreenVisible("12345678", undefined)).toBe(true);
    expect(codeScreenVisible("12345678", "12345678")).toBe(false);
  });
  it("shows a new code for a re-used device after the old one was closed", () => {
    expect(codeScreenVisible("87654321", "12345678")).toBe(true);
  });
});

describe("singleFlight", () => {
  it("skips a tick while the previous check is still running", async () => {
    let release!: (v: string) => void;
    const check = vi.fn(() => new Promise<string>((r) => { release = r; }));
    const seen: string[] = [];
    const poll = singleFlight(check, (r) => seen.push(r));
    const first = poll();
    expect(await poll()).toBe(false);
    expect(check).toHaveBeenCalledTimes(1);
    release("active");
    expect(await first).toBe(true);
    expect(seen).toEqual(["active"]);
    const again = poll();
    release("unknown");
    await again;
    expect(check).toHaveBeenCalledTimes(2);
  });
  it("runs again after a check fails", async () => {
    const poll = singleFlight(() => Promise.reject(new Error("x")), () => {});
    await expect(poll()).rejects.toThrow();
    await expect(poll()).rejects.toThrow();
  });
});
