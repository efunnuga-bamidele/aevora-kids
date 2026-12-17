import { beforeEach, describe, expect, it, vi } from "vitest";
import { releasedIds } from "@/lib/devices";

// deletePendingDevice is a server action: stand in for redirect, refresh and the session.
const redirect = vi.fn((url: string, type?: string) => { throw new Error(`REDIRECT ${url} ${type}`); });
vi.mock("next/navigation", () => ({ RedirectType: { push: "push", replace: "replace" }, redirect: (u: string, t?: string) => redirect(u, t) }));
vi.mock("next/cache", () => ({ refresh: () => {} }));
const eqs: [string, unknown][] = [];
let deleted = false;
let result: { data: { id: string }[] | null; error: { message: string } | null };
const supabase = {
  from: (t: string) => ({
    delete: () => {
      deleted = true;
      const q = { eq: (c: string, v: unknown) => { eqs.push([`${t}.${c}`, v]); return q; }, select: async () => result };
      return q;
    },
  }),
};
vi.mock("@/lib/dal", () => ({ requireParent: async () => ({ supabase, parent: { id: "p1" } }) }));

const { deletePendingDevice } = await import("@/app/(app)/devices/actions");
const ID = "123e4567-e89b-12d3-a456-426614174000";

describe("deletePendingDevice", () => {
  beforeEach(() => { eqs.length = 0; deleted = false; redirect.mockClear(); result = { data: [{ id: ID }], error: null }; });

  it("deletes only that device, and only while it is still waiting to be set up", async () => {
    await expect(deletePendingDevice(ID)).rejects.toThrow("REDIRECT /devices?notice=device_removed replace");
    expect(eqs).toEqual([["device.id", ID], ["device.owner_status", "pending"]]);
  });

  it("returns an error and stays on the page when the device was already set up (nothing deleted)", async () => {
    result = { data: [], error: null };
    expect((await deletePendingDevice(ID)).error).toMatch(/already be set up/);
    expect(redirect).not.toHaveBeenCalled();
  });

  it("rejects a malformed id without touching the database", async () => {
    expect((await deletePendingDevice("nope")).error).toBeTruthy();
    expect(deleted).toBe(false);
  });
});

describe("releasedIds", () => {
  it("collects the devices with a done release command", () => {
    expect([...releasedIds([{ device_id: "a" }, { device_id: "b" }, { device_id: "a" }])].sort()).toEqual(["a", "b"]);
    expect(releasedIds(null).size).toBe(0);
  });
});

describe("deletePendingDevice from a child's page", () => {
  beforeEach(() => { eqs.length = 0; redirect.mockClear(); result = { data: [{ id: ID }], error: null }; });
  const CHILD = "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f";

  it("goes back to that child's page", async () => {
    await expect(deletePendingDevice(ID, CHILD)).rejects.toThrow(`REDIRECT /children/${CHILD}?notice=setup_cancelled replace`);
  });

  it("ignores a malformed child id and goes to the Devices list", async () => {
    await expect(deletePendingDevice(ID, "../x")).rejects.toThrow("REDIRECT /devices?notice=device_removed replace");
  });
});
