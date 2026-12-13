import { beforeEach, describe, expect, it, vi } from "vitest";

// removeDevice is a server action: stand in for redirect, refresh and the session.
const redirect = vi.fn((url: string, type?: string) => { throw new Error(`REDIRECT ${url} ${type}`); });
vi.mock("next/navigation", () => ({ RedirectType: { push: "push", replace: "replace" }, redirect: (u: string, t?: string) => redirect(u, t) }));
vi.mock("next/cache", () => ({ refresh: () => {} }));
const eqs: [string, unknown][] = [];
let tableUsed = "";
let deleted = false;
let result: { data: { id: string }[] | null; error: { message: string } | null };
const supabase = {
  from: (t: string) => {
    tableUsed = t;
    return {
      delete: () => {
        deleted = true;
        const q = { eq: (c: string, v: unknown) => { eqs.push([c, v]); return q; }, select: async () => result };
        return q;
      },
    };
  },
};
vi.mock("@/lib/dal", () => ({ requireParent: async () => ({ supabase, parent: { id: "p1" } }) }));

const { removeDevice } = await import("@/app/(app)/devices/actions");
const ID = "123e4567-e89b-12d3-a456-426614174000";

describe("removeDevice", () => {
  beforeEach(() => { eqs.length = 0; tableUsed = ""; deleted = false; redirect.mockClear(); result = { data: [{ id: ID }], error: null }; });

  it("deletes only that device and redirects with the notice", async () => {
    await expect(removeDevice(ID)).rejects.toThrow("REDIRECT /devices?notice=device_removed replace");
    expect(tableUsed).toBe("device");
    expect(eqs).toEqual([["id", ID]]);
  });

  it("returns an error and does not redirect when no row was deleted", async () => {
    result = { data: [], error: null };
    expect(await removeDevice(ID)).toEqual({ error: expect.stringContaining("Could not remove") });
    expect(redirect).not.toHaveBeenCalled();
  });

  it("returns an error and does not redirect when the delete fails", async () => {
    result = { data: null, error: { message: "boom" } };
    expect((await removeDevice(ID)).error).toBeTruthy();
    expect(redirect).not.toHaveBeenCalled();
  });

  it("rejects a malformed id without touching the database", async () => {
    expect((await removeDevice("nope")).error).toBeTruthy();
    expect(deleted).toBe(false);
  });
});
