import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import manifest from "@/app/manifest";

// Width and height of a PNG, from its IHDR chunk.
function pngSize(file: string) {
  const buf = readFileSync(file);
  expect(buf.subarray(1, 4).toString("latin1")).toBe("PNG");
  return `${buf.readUInt32BE(16)}x${buf.readUInt32BE(20)}`;
}

describe("web app manifest", () => {
  const m = manifest();

  it("opens full screen from the home screen at the dashboard", () => {
    expect(m.display).toBe("standalone");
    expect(m.start_url).toBe("/");
    expect(m.name).toBe("Novrin Parent");
  });

  it("lists icons that exist in public/ at the sizes it claims", () => {
    const icons = m.icons ?? [];
    expect(icons.map((i) => i.sizes)).toEqual(expect.arrayContaining(["192x192", "512x512"]));
    expect(icons.some((i) => i.purpose === "maskable")).toBe(true);
    for (const icon of icons) {
      expect(pngSize(join(__dirname, "..", "public", icon.src))).toBe(icon.sizes);
    }
  });

  it("has the apple touch icon the layout points to", () => {
    expect(pngSize(join(__dirname, "..", "public", "icons", "apple-touch-icon.png"))).toBe("180x180");
  });
});
