import { beforeEach, describe, expect, it, vi } from "vitest";

// decideRequest is a server action: stand in for redirect, the session and command issuing.
const redirect = vi.fn((url: string) => { throw new Error(`REDIRECT ${url}`); });
vi.mock("next/navigation", () => ({ redirect: (u: string) => redirect(u) }));
const updates: Record<string, unknown>[] = [];
let decided: { child_id: string; kind: string; detail: unknown } | null;
const supabase = {
  from: () => ({
    update: (vals: Record<string, unknown>) => {
      updates.push(vals);
      const q = { eq: () => q, select: () => q, maybeSingle: async () => ({ data: decided, error: null }), then: (r: (v: unknown) => void) => r({ error: null }) };
      return q;
    },
  }),
};
vi.mock("@/lib/dal", () => ({ requireParent: async () => ({ supabase, parent: { id: "p1" } }) }));
const issue = vi.fn();
// The child's active phones; a phone in `failing` cannot be sent the command. `sends` records each phone that was tried.
let phones: string[];
const failing = new Set<string>();
const sends: string[] = [];
const tryPhones = (skip: readonly string[]) => {
  const todo = phones.filter((p) => !skip.includes(p));
  sends.push(...todo);
  const sent = todo.filter((p) => !failing.has(p));
  return { ok: sent.length === todo.length, sent };
};
vi.mock("@/lib/issue-command", () => ({
  issueToActiveDevices: async (...a: unknown[]) => (issue(...a), tryPhones([]).ok),
  // With a platform (approve_install: Android only) and no such phone, the real helper reports `none`.
  issueToActiveDevicesExcept: async (...a: unknown[]) => (issue(...a), a[5] && phones.length === 0 ? { ok: true, sent: [], none: true } : tryPhones(a[4] as string[])),
}));

const { decideRequest } = await import("@/app/(app)/requests/actions");
const form = () => { const f = new FormData(); f.append("id", "123e4567-e89b-12d3-a456-426614174000"); f.append("decision", "approve"); return f; };

describe("decideRequest", () => {
  beforeEach(() => {
    updates.length = 0; redirect.mockClear(); issue.mockReset(); sends.length = 0; failing.clear(); phones = ["d1"];
    decided = { child_id: "c1", kind: "more_time", detail: { minutes: 30 } };
  });

  it("puts the request back to pending when the bonus could not be queued", async () => {
    failing.add("d1");
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=send_failed");
    expect(updates.at(-1)).toEqual({ status: "pending", decided_by: null, decided_at: null, detail: { minutes: 30, sent_to: [] } });
  });

  it("keeps the approval when the bonus was queued", async () => {
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=approved");
    expect(issue.mock.calls[0].slice(0, 4)).toEqual([supabase, ["c1"], "bonus", { minutes: 30 }]);
    expect(updates).toHaveLength(1);
  });

  it("trying again after one of two phones failed sends the bonus only to the phone that missed it", async () => {
    phones = ["d1", "d2"];
    failing.add("d2");
    decided = { child_id: "c1", kind: "more_time", detail: { minutes: 45, reason: "maths" } };
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=send_failed");
    const back = updates.at(-1)!;
    expect(back).toEqual({ status: "pending", decided_by: null, decided_at: null, detail: { minutes: 45, reason: "maths", sent_to: ["d1"] } });

    // The parent taps Approve again; d2 is reachable now. The row comes back with what was written above.
    failing.clear(); sends.length = 0;
    decided = { child_id: "c1", kind: "more_time", detail: back.detail };
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=approved");
    expect(sends).toEqual(["d2"]);
  });

  it("a second failure keeps the phones that got it before and adds the ones that got it now", async () => {
    phones = ["d1", "d2", "d3"];
    failing.add("d3");
    decided = { child_id: "c1", kind: "more_data", detail: { mb: 100, sent_to: ["d1"] } };
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=send_failed");
    expect(sends).toEqual(["d2", "d3"]);
    expect(updates.at(-1)).toMatchObject({ status: "pending", detail: { mb: 100, sent_to: ["d1", "d2"] } });
  });

  it("when every phone already got it, approving again just approves", async () => {
    phones = ["d1", "d2"];
    decided = { child_id: "c1", kind: "more_time", detail: { sent_to: ["d1", "d2"] } };
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=approved");
    expect(sends).toEqual([]);
    expect(updates).toHaveLength(1);
  });

  it("approving an app install sends approve_install to the child's Android phones only", async () => {
    decided = { child_id: "c1", kind: "install_app", detail: { app_name: "Duolingo", package: "com.duolingo" } };
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=approved");
    expect(issue.mock.calls[0]).toEqual([supabase, ["c1"], "approve_install", { app_name: "Duolingo", minutes: 60, package: "com.duolingo" }, [], "android"]);
    expect(updates).toHaveLength(1);
  });

  it("an app install approved for a child with no phone stays approved, and says so", async () => {
    phones = [];
    decided = { child_id: "c1", kind: "install_app", detail: { app_name: "Duolingo" } };
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=approved_no_phone");
    expect(updates).toHaveLength(1);
  });

  it("an app install with no usable name stays approved, sends nothing, and says so", async () => {
    decided = { child_id: "c1", kind: "install_app", detail: { app_name: " \n " } };
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=approved_nothing_to_send");
    expect(issue).not.toHaveBeenCalled();
    expect(updates).toHaveLength(1);
  });

  it("other approvals still go to every active device", async () => {
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=approved");
    expect(issue.mock.calls[0][5]).toBeUndefined();
  });
});
