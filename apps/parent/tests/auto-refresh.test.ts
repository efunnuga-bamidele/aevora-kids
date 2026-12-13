import { describe, expect, it } from "vitest";
import { isWaiting, refreshDelayMs } from "@/lib/auto-refresh";

describe("device page auto-refresh", () => {
  it("refreshes quickly while a command waits and slowly otherwise", () => {
    expect(refreshDelayMs(true)).toBe(4_000);
    expect(refreshDelayMs(false)).toBe(30_000);
  });
  it("treats queued and delivered as waiting, done and failed as finished", () => {
    expect(isWaiting("queued")).toBe(true);
    expect(isWaiting("delivered")).toBe(true);
    expect(isWaiting("done")).toBe(false);
    expect(isWaiting("failed")).toBe(false);
  });
});
