import { readdirSync, readFileSync, statSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";

// Novrin Parent (the Android tablet app) shows the dashboard in a WebView that displays no
// browser dialogs: window.confirm() returns false there, so a button guarded by it silently
// does nothing (the Lock button never sent a lock). Confirm inside the page instead.
const ROOT = path.resolve(__dirname, "..");
const DIRS = ["app", "components", "lib"];
const DIALOG = /(?<![\w.])(?:window\.)?(?:confirm|alert|prompt)\s*\(/;

function sources(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const full = path.join(dir, name);
    if (statSync(full).isDirectory()) return sources(full);
    return /\.(tsx?|jsx?)$/.test(name) ? [full] : [];
  });
}

describe("no browser dialogs in the dashboard", () => {
  it("never calls confirm, alert or prompt", () => {
    const offenders = DIRS.flatMap((d) => sources(path.join(ROOT, d)))
      .flatMap((file) =>
        readFileSync(file, "utf8")
          .split("\n")
          .map((line, i) => ({ line, at: `${path.relative(ROOT, file)}:${i + 1}` }))
          .filter(({ line }) => !line.trim().startsWith("//") && DIALOG.test(line))
          .map(({ at }) => at),
      );
    expect(offenders).toEqual([]);
  });
});
