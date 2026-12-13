import { beforeEach, describe, expect, it, vi } from "vitest";

// saveChild is a server action: stand in for redirect, the session and the database.
const redirect = vi.fn((url: string) => { throw new Error(`REDIRECT ${url}`); });
vi.mock("next/navigation", () => ({ redirect: (u: string) => redirect(u) }));
const CHILD = "123e4567-e89b-12d3-a456-426614174000";
const rpc = vi.fn();
const supabase = {
  from: (t: string) => ({
    select: () => (t === "class_level"
      ? Promise.resolve({ data: [{ code: "JSS1" }], error: null })
      : { eq: () => Promise.resolve({ data: [], error: null }) }),
  }),
  rpc: (...a: unknown[]) => rpc(...a),
};
vi.mock("@/lib/dal", () => ({ requireParent: async () => ({ supabase, parent: { id: "p1" } }) }));

const { saveChild } = await import("@/app/(app)/children/actions");
const form = () => {
  const f = new FormData();
  f.append("name", "Test Child"); f.append("birth_year", "2014"); f.append("profile_type", "senior"); f.append("class_level", "JSS1");
  return f;
};

describe("saveChild", () => {
  beforeEach(() => { rpc.mockReset(); redirect.mockClear(); });

  it("sends a new child to their page to add a device", async () => {
    rpc.mockResolvedValue({ data: CHILD, error: null });
    await expect(saveChild(null, { seq: 0 }, form())).rejects.toThrow(`REDIRECT /children/${CHILD}?added=1`);
    expect(rpc.mock.calls[0][0]).toBe("add_child");
  });

  it("stays on the form with an error when the child could not be added", async () => {
    rpc.mockResolvedValue({ data: null, error: { message: "boom" } });
    const r = await saveChild(null, { seq: 0 }, form());
    expect(r.errors?.form).toMatch(/Could not add the child/);
    expect(redirect).not.toHaveBeenCalled();
  });

  it("goes back to the children list after editing an existing child", async () => {
    rpc.mockResolvedValue({ data: null, error: null });
    await expect(saveChild(CHILD, { seq: 0 }, form())).rejects.toThrow("REDIRECT");
    expect(redirect).toHaveBeenCalledWith("/children");
    expect(rpc.mock.calls[0][0]).toBe("update_child");
  });
});
