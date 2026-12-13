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
vi.mock("@/lib/issue-command", () => ({ issueToActiveDevices: (...a: unknown[]) => issue(...a) }));

const { decideRequest } = await import("@/app/(app)/requests/actions");
const form = () => { const f = new FormData(); f.append("id", "123e4567-e89b-12d3-a456-426614174000"); f.append("decision", "approve"); return f; };

describe("decideRequest", () => {
  beforeEach(() => { updates.length = 0; redirect.mockClear(); issue.mockReset(); decided = { child_id: "c1", kind: "more_time", detail: { minutes: 30 } }; });

  it("puts the request back to pending when the bonus could not be queued", async () => {
    issue.mockResolvedValue(false);
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=send_failed");
    expect(updates.at(-1)).toEqual({ status: "pending", decided_by: null, decided_at: null });
  });

  it("keeps the approval when the bonus was queued", async () => {
    issue.mockResolvedValue(true);
    await expect(decideRequest(form())).rejects.toThrow("REDIRECT /requests?notice=approved");
    expect(issue).toHaveBeenCalledWith(supabase, ["c1"], "bonus", { minutes: 30 });
    expect(updates).toHaveLength(1);
  });
});
