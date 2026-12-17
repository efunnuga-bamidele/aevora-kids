// Checks windowsUserName in lib/devices.ts against shared/test-vectors/windows-user-name.json (the Android parent app reads the same file).
import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { windowsUserName } from "@/lib/devices";

const file = path.resolve(__dirname, "../../../shared/test-vectors/windows-user-name.json");
const vectors: { cases: { name: string; expected: string }[] } = JSON.parse(fs.readFileSync(file, "utf8"));

describe("windows-user-name.json", () => {
  it("has cases", () => expect(vectors.cases.length).toBeGreaterThanOrEqual(8));
  it.each(vectors.cases.map((c) => [JSON.stringify(c.name), c] as const))("%s", (_, c) => expect(windowsUserName(c.name)).toBe(c.expected));
});
