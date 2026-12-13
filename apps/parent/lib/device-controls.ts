// Phone controls a parent sets per child, stored in rule_set.device_controls (supabase/migrations/
// 20261213180000_device_controls.sql). Pure: no I/O, so it is unit-tested (tests/device-controls.test.ts).
// An absent key means its default; a stored value this app does not understand is read as the default.

export const INSTALLS = ["none", "store", "all"] as const;
export type Installs = (typeof INSTALLS)[number];
export const APP_STATES = ["on", "off", "banned"] as const;
export type AppState = (typeof APP_STATES)[number];

export type DeviceControls = {
  installs: Installs;
  usb_file_transfer: boolean;
  camera: boolean;
  safe_browsing: boolean;
  apps: Record<string, "off" | "banned">;
  protected_apps: string[];
};

export const DEFAULT_CONTROLS: DeviceControls = {
  installs: "none", usb_file_transfer: false, camera: true, safe_browsing: false, apps: {}, protected_apps: [],
};

/** Novrin Kids itself: never paused, banned or protected from here. */
export const NOVRIN_PACKAGE = "org.novrin.kids";
export const MAX_APP_ENTRIES = 500;
const PACKAGE_RE = /^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+$/;

export const isPackageName = (s: string) => s.length <= 255 && PACKAGE_RE.test(s);

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
/** A stored package we act on: valid, and not Novrin Kids. */
const usable = (p: unknown): p is string => typeof p === "string" && isPackageName(p) && p !== NOVRIN_PACKAGE;

/** The stored JSON object as-is (so a save can keep keys it does not change), or {} if it is not an object. */
export const rawControls = (json: unknown): Record<string, unknown> => (isObject(json) ? json : {});

/** Tolerant read of rule_set.device_controls: unknown or invalid values fall back to their defaults. */
export function parseDeviceControls(json: unknown): DeviceControls {
  const o = rawControls(json);
  const apps: DeviceControls["apps"] = {};
  if (isObject(o.apps)) {
    for (const [p, s] of Object.entries(o.apps)) {
      if (Object.keys(apps).length >= MAX_APP_ENTRIES) break;
      if (usable(p) && (s === "off" || s === "banned")) apps[p] = s;
    }
  }
  const protectedApps = Array.isArray(o.protected_apps)
    ? [...new Set(o.protected_apps.filter(usable))].slice(0, MAX_APP_ENTRIES) : [];
  return {
    installs: (INSTALLS as readonly unknown[]).includes(o.installs) ? (o.installs as Installs) : DEFAULT_CONTROLS.installs,
    usb_file_transfer: typeof o.usb_file_transfer === "boolean" ? o.usb_file_transfer : DEFAULT_CONTROLS.usb_file_transfer,
    camera: typeof o.camera === "boolean" ? o.camera : DEFAULT_CONTROLS.camera,
    safe_browsing: typeof o.safe_browsing === "boolean" ? o.safe_browsing : DEFAULT_CONTROLS.safe_browsing,
    apps,
    protected_apps: protectedApps,
  };
}

/** One change a parent submits from the Phone controls page. */
export type ControlChange =
  | { control: "installs"; value: Installs }
  | { control: "usb_file_transfer" | "camera" | "safe_browsing"; value: boolean }
  | { control: "app"; package: string; state: AppState; protect: boolean }
  | { control: "ban"; package: string };

export type ChangeResult = { ok: true; change: ControlChange } | { ok: false; errors: Record<string, string> };

const NOVRIN_ERROR = "Novrin Kids always stays on. It can't be paused, banned or protected here.";
const PACKAGE_ERROR = "Enter the app's package name, e.g. com.zhiliaoapp.musically (letters, digits and dots).";

/**
 * Parts of Android that must never be turned off or banned: without them the phone loses calls, internet or
 * the way back (Novrin's own sync). The phone refuses these too; this gives the parent a clear message.
 * Chrome is a normal app despite its name.
 */
const SYSTEM_PREFIXES = ["android.", "com.android.", "com.google.android.gms", "com.google.android.gsf",
  "com.google.android.networkstack", "com.google.android.permissioncontroller", "com.google.android.packageinstaller",
  "com.google.android.ext.", "com.google.android.apps.nexuslauncher"];
const NOT_SYSTEM = new Set(["com.android.chrome"]);
export const isProtectedSystemPackage = (pkg: string) =>
  pkg === "android" || (!NOT_SYSTEM.has(pkg) && SYSTEM_PREFIXES.some((p) => pkg.startsWith(p)));
const SYSTEM_ERROR = "This is part of Android itself. Turning it off could stop calls or internet, so it can't be changed here.";

function packageField(get: (k: string) => string): { ok: true; pkg: string } | { ok: false; errors: Record<string, string> } {
  const pkg = get("package");
  if (pkg === NOVRIN_PACKAGE) return { ok: false, errors: { package: NOVRIN_ERROR } };
  if (!isPackageName(pkg)) return { ok: false, errors: { package: PACKAGE_ERROR } };
  return { ok: true, pkg };
}

/**
 * Checks one submitted change. Form fields: control, and by control: value (installs: none|store|all;
 * usb_file_transfer, camera, safe_browsing: true|false), package + state (on|off|banned) + protect (checkbox) for
 * app, package for ban.
 */
export function parseControlForm(form: FormData): ChangeResult {
  const get = (k: string) => String(form.get(k) ?? "").trim();
  const control = get("control");
  switch (control) {
    case "installs": {
      const v = get("value");
      if (!(INSTALLS as readonly string[]).includes(v)) return { ok: false, errors: { value: "Choose how new apps may be installed." } };
      return { ok: true, change: { control, value: v as Installs } };
    }
    case "usb_file_transfer": case "camera": case "safe_browsing": {
      const v = get("value");
      if (v !== "true" && v !== "false") return { ok: false, errors: { value: "Choose one of the options." } };
      return { ok: true, change: { control, value: v === "true" } };
    }
    case "app": {
      const p = packageField(get);
      if (!p.ok) return p;
      const state = get("state");
      if (!(APP_STATES as readonly string[]).includes(state)) return { ok: false, errors: { state: "Choose On, Off or Banned." } };
      if (state !== "on" && isProtectedSystemPackage(p.pkg)) return { ok: false, errors: { package: SYSTEM_ERROR } };
      return { ok: true, change: { control, package: p.pkg, state: state as AppState, protect: form.has("protect") } };
    }
    case "ban": {
      const p = packageField(get);
      if (!p.ok) return p;
      if (isProtectedSystemPackage(p.pkg)) return { ok: false, errors: { package: SYSTEM_ERROR } };
      return { ok: true, change: { control, package: p.pkg } };
    }
    default:
      return { ok: false, errors: { form: "Unknown setting." } };
  }
}

export type PatchResult = { ok: true; patch: Partial<DeviceControls> } | { ok: false; errors: Record<string, string> };

const TOO_MANY = `You can list up to ${MAX_APP_ENTRIES} apps. Turn some back on first.`;

/** The keys of device_controls that a change sets, with their new values (computed from the current controls). */
export function patchFor(current: DeviceControls, change: ControlChange): PatchResult {
  switch (change.control) {
    case "installs": case "usb_file_transfer": case "camera": case "safe_browsing":
      return { ok: true, patch: { [change.control]: change.value } };
    case "ban":
      return setApp(current, change.package, "banned");
    case "app": {
      const apps = setApp(current, change.package, change.state);
      if (!apps.ok) return apps;
      const others = current.protected_apps.filter((p) => p !== change.package);
      if (change.protect && others.length >= MAX_APP_ENTRIES) return { ok: false, errors: { form: TOO_MANY } };
      return { ok: true, patch: { ...apps.patch, protected_apps: change.protect ? [...others, change.package] : others } };
    }
  }
}

function setApp(current: DeviceControls, pkg: string, state: AppState): PatchResult {
  const apps = { ...current.apps };
  delete apps[pkg];
  if (state !== "on") {
    if (Object.keys(apps).length >= MAX_APP_ENTRIES) return { ok: false, errors: { form: TOO_MANY } };
    apps[pkg] = state;
  }
  return { ok: true, patch: { apps } };
}

/** One app row for the page: reported apps from all of a child's devices, plus listed apps not installed anywhere. */
export type AppRow = { package: string; label: string; system: boolean; installed: boolean; state: AppState; protect: boolean };

/**
 * device_app rows from all of a child's devices, merged by package (first non-empty label; system only if every
 * device says so), plus any app in the controls that no device reports. Novrin Kids is left out. Sorted by label.
 */
export function appRows(reported: { package: string; label: string; system: boolean }[], controls: DeviceControls): AppRow[] {
  const byPkg = new Map<string, AppRow>();
  const row = (pkg: string, label: string, system: boolean, installed: boolean): AppRow =>
    ({ package: pkg, label, system, installed, state: controls.apps[pkg] ?? "on", protect: controls.protected_apps.includes(pkg) });
  for (const r of reported) {
    if (r.package === NOVRIN_PACKAGE) continue;
    const seen = byPkg.get(r.package);
    if (!seen) byPkg.set(r.package, row(r.package, r.label.trim(), r.system, true));
    else byPkg.set(r.package, { ...seen, label: seen.label || r.label.trim(), system: seen.system && r.system });
  }
  for (const pkg of [...Object.keys(controls.apps), ...controls.protected_apps]) {
    if (!byPkg.has(pkg)) byPkg.set(pkg, row(pkg, "", false, false));
  }
  const name = (a: AppRow) => (a.label || a.package).toLowerCase();
  return [...byPkg.values()].sort((a, b) => name(a).localeCompare(name(b)));
}

/** Whether a row is shown: system apps only when asked for, unless the parent has changed them. */
export const isShown = (a: AppRow, showSystem: boolean) => showSystem || !a.system || a.state !== "on" || a.protect;
