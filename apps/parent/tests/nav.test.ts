import { describe, expect, it } from "vitest";
import { isCurrent } from "@/lib/nav";

describe("isCurrent", () => {
  it("matches Home only on the home page", () => {
    expect(isCurrent("/", "/")).toBe(true);
    expect(isCurrent("/devices", "/")).toBe(false);
  });

  it("matches a section and the pages below it, not a longer name", () => {
    expect(isCurrent("/devices", "/devices")).toBe(true);
    expect(isCurrent("/devices/123", "/devices")).toBe(true);
    expect(isCurrent("/devicesx", "/devices")).toBe(false);
  });

  it("matches the extra sections a tab stands for (More covers settings and the rest)", () => {
    expect(isCurrent("/settings", "/more", ["/settings", "/data"])).toBe(true);
    expect(isCurrent("/data", "/more", ["/settings", "/data"])).toBe(true);
    expect(isCurrent("/requests", "/more", ["/settings", "/data"])).toBe(false);
  });
});
