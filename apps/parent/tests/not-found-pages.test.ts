import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

const read = (p: string) => readFileSync(join(__dirname, "..", p), "utf8");

describe("pages that are gone or failed", () => {
  it("leaving a deleted device replaces it in history, so Back cannot reopen it", () => {
    const actions = read("app/(app)/devices/actions.ts");
    const redirects = actions.match(/redirect\("\/devices\?notice=device_removed"[^)]*\)/g) ?? [];
    expect(redirects.length).toBe(2);
    for (const r of redirects) expect(r).toContain("RedirectType.replace");
  });

  it("a failed lookup is an error, not 'page not found'", () => {
    for (const p of ["app/(app)/devices/[id]/page.tsx", "app/(app)/children/[id]/page.tsx"]) {
      expect(read(p)).toMatch(/if \(error\) throw new Error\(error\.message\);[^\n]*\n\s*if \(!\w+\) notFound\(\);/);
    }
  });

  it("the app has its own friendly not-found and error pages", () => {
    expect(read("app/(app)/not-found.tsx")).toContain("Go to Devices");
    expect(read("app/(app)/error.tsx")).toContain("Try again");
  });
});
