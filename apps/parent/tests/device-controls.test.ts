import { describe, expect, it } from "vitest";
import {
  DEFAULT_CONTROLS, MAX_APP_ENTRIES, appRows, isPackageName, isShown, parseControlForm, parseDeviceControls, patchFor,
} from "@/lib/device-controls";

const form = (o: Record<string, string>) => { const f = new FormData(); Object.entries(o).forEach(([k, v]) => f.append(k, v)); return f; };
const many = (n: number) => Array.from({ length: n }, (_, i) => `com.example.app${i}`);

describe("parseDeviceControls", () => {
  it("reads absent keys, null and non-objects as the defaults", () => {
    for (const j of [{}, null, undefined, "x", 3, []]) expect(parseDeviceControls(j)).toEqual(DEFAULT_CONTROLS);
    expect(DEFAULT_CONTROLS).toEqual({ installs: "none", usb_file_transfer: false, camera: true, safe_browsing: false, apps: {}, protected_apps: [] });
  });

  it("keeps valid values", () => {
    expect(parseDeviceControls({
      installs: "store", usb_file_transfer: true, camera: false, safe_browsing: true,
      apps: { "com.whatsapp": "off", "com.zhiliaoapp.musically": "banned" }, protected_apps: ["com.whatsapp"],
    })).toEqual({
      installs: "store", usb_file_transfer: true, camera: false, safe_browsing: true,
      apps: { "com.whatsapp": "off", "com.zhiliaoapp.musically": "banned" }, protected_apps: ["com.whatsapp"],
    });
  });

  it("falls back per key on unknown or invalid values and drops bad app entries", () => {
    expect(parseDeviceControls({
      installs: "everything", usb_file_transfer: "yes", camera: 0, safe_browsing: null,
      apps: { "com.ok": "banned", "com.on": "on", "bad name": "off", "org.novrin.kids": "banned", nodots: "off" },
      protected_apps: ["com.ok", "com.ok", 7, "1com.bad", "org.novrin.kids"],
    })).toEqual({ ...DEFAULT_CONTROLS, apps: { "com.ok": "banned" }, protected_apps: ["com.ok"] });
  });

  it("reads at most 500 entries", () => {
    const c = parseDeviceControls({ apps: Object.fromEntries(many(600).map((p) => [p, "off"])), protected_apps: many(600) });
    expect(Object.keys(c.apps)).toHaveLength(MAX_APP_ENTRIES);
    expect(c.protected_apps).toHaveLength(MAX_APP_ENTRIES);
  });
});

describe("isPackageName", () => {
  it("accepts Android package names and rejects others", () => {
    for (const p of ["com.whatsapp", "com.zhiliaoapp.musically", "a.b", "Com.Example_1.x2"]) expect(isPackageName(p), p).toBe(true);
    for (const p of ["", "whatsapp", "1com.x", "com..x", "com.x.", ".com.x", "com.what sapp", "com.x-y", "com.x/y", "_a.b"])
      expect(isPackageName(p), p).toBe(false);
    expect(isPackageName(`a.${"b".repeat(253)}`)).toBe(true);
    expect(isPackageName(`a.${"b".repeat(254)}`)).toBe(false);
  });
});

describe("parseControlForm", () => {
  it("parses each kind of change", () => {
    expect(parseControlForm(form({ control: "installs", value: "all" }))).toEqual({ ok: true, change: { control: "installs", value: "all" } });
    expect(parseControlForm(form({ control: "camera", value: "false" }))).toEqual({ ok: true, change: { control: "camera", value: false } });
    expect(parseControlForm(form({ control: "safe_browsing", value: "true" }))).toEqual({ ok: true, change: { control: "safe_browsing", value: true } });
    expect(parseControlForm(form({ control: "usb_file_transfer", value: "true" })).ok).toBe(true);
    expect(parseControlForm(form({ control: "app", package: "com.whatsapp", state: "off", protect: "on" })))
      .toEqual({ ok: true, change: { control: "app", package: "com.whatsapp", state: "off", protect: true } });
    expect(parseControlForm(form({ control: "app", package: "com.whatsapp", state: "on" })))
      .toEqual({ ok: true, change: { control: "app", package: "com.whatsapp", state: "on", protect: false } });
    expect(parseControlForm(form({ control: "ban", package: " com.zhiliaoapp.musically " })))
      .toEqual({ ok: true, change: { control: "ban", package: "com.zhiliaoapp.musically" } });
  });

  it("rejects unknown controls and values", () => {
    expect(parseControlForm(form({ control: "wifi", value: "true" })).ok).toBe(false);
    expect(parseControlForm(form({ control: "installs", value: "some" })).ok).toBe(false);
    expect(parseControlForm(form({ control: "camera", value: "on" })).ok).toBe(false);
    expect(parseControlForm(form({ control: "app", package: "com.whatsapp", state: "paused" })).ok).toBe(false);
  });

  it("rejects bad package names with a field error", () => {
    for (const p of ["", "tiktok", "com.tik tok", "com.x-y", `a.${"b".repeat(254)}`]) {
      const r = parseControlForm(form({ control: "ban", package: p }));
      expect(!r.ok && r.errors.package, p).toMatch(/package name/);
    }
  });

  it("never lets Novrin Kids be paused, banned or protected", () => {
    for (const f of [{ control: "ban" }, { control: "app", state: "off" }, { control: "app", state: "banned" }, { control: "app", state: "on", protect: "on" }] as Record<string, string>[]) {
      const r = parseControlForm(form({ ...f, package: "org.novrin.kids" }));
      expect(!r.ok && r.errors.package).toMatch(/Novrin Kids always stays on/);
    }
  });
});

describe("patchFor", () => {
  const current = { ...DEFAULT_CONTROLS, apps: { "com.a.b": "off" as const }, protected_apps: ["com.a.b"] };

  it("sets only the key that changed", () => {
    expect(patchFor(current, { control: "camera", value: false })).toEqual({ ok: true, patch: { camera: false } });
    expect(patchFor(current, { control: "ban", package: "com.x.y" })).toEqual({ ok: true, patch: { apps: { "com.a.b": "off", "com.x.y": "banned" } } });
  });

  it("turning an app on removes it; unticking removes its protection", () => {
    expect(patchFor(current, { control: "app", package: "com.a.b", state: "on", protect: false }))
      .toEqual({ ok: true, patch: { apps: {}, protected_apps: [] } });
    expect(patchFor(current, { control: "app", package: "com.c.d", state: "banned", protect: true }))
      .toEqual({ ok: true, patch: { apps: { "com.a.b": "off", "com.c.d": "banned" }, protected_apps: ["com.a.b", "com.c.d"] } });
  });

  it("refuses a 501st app but still allows changing one already listed", () => {
    const full = { ...DEFAULT_CONTROLS, apps: Object.fromEntries(many(500).map((p) => [p, "off" as const])), protected_apps: many(500) };
    expect(patchFor(full, { control: "ban", package: "com.new.one" }).ok).toBe(false);
    expect(patchFor(full, { control: "app", package: "com.new.one", state: "on", protect: true }).ok).toBe(false);
    expect(patchFor(full, { control: "app", package: "com.example.app0", state: "banned", protect: true }).ok).toBe(true);
  });
});

describe("appRows", () => {
  it("merges apps from all devices, adds listed apps not installed, leaves out Novrin, sorts by name", () => {
    const rows = appRows([
      { package: "com.whatsapp", label: "", system: false },
      { package: "com.whatsapp", label: "WhatsApp", system: false },
      { package: "com.android.settings", label: "Settings", system: true },
      { package: "com.android.chrome", label: "Chrome", system: true },
      { package: "com.android.chrome", label: "Chrome", system: false },
      { package: "org.novrin.kids", label: "Novrin Kids", system: false },
    ], { ...DEFAULT_CONTROLS, apps: { "com.zhiliaoapp.musically": "banned" }, protected_apps: ["com.whatsapp"] });
    expect(rows.map((r) => [r.package, r.label, r.system, r.installed, r.state, r.protect])).toEqual([
      ["com.android.chrome", "Chrome", false, true, "on", false],
      ["com.zhiliaoapp.musically", "", false, false, "banned", false],
      ["com.android.settings", "Settings", true, true, "on", false],
      ["com.whatsapp", "WhatsApp", false, true, "on", true],
    ]);
    const settings = rows[2];
    expect(isShown(settings, false)).toBe(false);
    expect(isShown(settings, true)).toBe(true);
    expect(isShown({ ...settings, state: "off" }, false)).toBe(true);
  });
});

describe("parts of Android cannot be turned off or banned", () => {
  const form = (fields: Record<string, string>) => { const f = new FormData(); for (const [k, v] of Object.entries(fields)) f.set(k, v); return f; };
  it("refuses banning or pausing system packages, but allows turning them back on", async () => {
    const { parseControlForm } = await import("@/lib/device-controls");
    for (const pkg of ["com.android.phone", "com.google.android.gms", "android.ext.services", "com.google.android.networkstack"]) {
      expect(parseControlForm(form({ control: "ban", package: pkg })).ok).toBe(false);
      expect(parseControlForm(form({ control: "app", package: pkg, state: "off" })).ok).toBe(false);
      expect(parseControlForm(form({ control: "app", package: pkg, state: "on" })).ok).toBe(true);
    }
  });
  it("still allows normal apps, including Chrome and YouTube", async () => {
    const { parseControlForm } = await import("@/lib/device-controls");
    for (const pkg of ["com.android.chrome", "com.google.android.youtube", "com.zhiliaoapp.musically"]) {
      expect(parseControlForm(form({ control: "ban", package: pkg })).ok).toBe(true);
    }
  });
});
