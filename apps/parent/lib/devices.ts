// Pure helpers for the Devices pages. No I/O and no secrets, so they are unit-tested (tests/devices.test.ts)
// and safe to import from Client Components.

export const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Platforms a parent can enrol from Novrin Parent (iPad comes later). */
export const ENROL_PLATFORMS = ["android", "windows"] as const;
export type EnrolPlatform = (typeof ENROL_PLATFORMS)[number];
export const PLATFORM_LABELS: Record<string, string> = { android: "Android phone", windows: "Windows laptop", ipad: "iPad" };
export const STATUS_LABELS: Record<string, string> = { pending: "Waiting to be set up", active: "Active", lost: "Lost", retired: "Retired" };

export type NewDevice = { childId: string; platform: EnrolPlatform };

export function parseNewDevice(form: FormData): { ok: true; value: NewDevice } | { ok: false; error: string } {
  const childId = String(form.get("child_id") ?? "");
  const platform = String(form.get("platform") ?? "");
  if (!UUID_RE.test(childId)) return { ok: false, error: "Choose a child." };
  if (!(ENROL_PLATFORMS as readonly string[]).includes(platform)) return { ok: false, error: "Choose Android or Windows." };
  return { ok: true, value: { childId, platform: platform as EnrolPlatform } };
}

/** "12345678" -> "1234 5678". */
export function formatEnrolCode(code: string): string {
  return code.length === 8 ? `${code.slice(0, 4)} ${code.slice(4)}` : code;
}

/** "mm:ss" left until expiry, or null once expired. */
export function countdown(expiresAtMs: number, nowMs: number): string | null {
  const s = Math.ceil((expiresAtMs - nowMs) / 1000);
  if (s <= 0) return null;
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

/** "just now", "5 min ago", "3 h ago", "2 days ago", or "never". */
export function relativeTime(iso: string | null, nowMs: number): string {
  if (!iso) return "never";
  const s = Math.max(0, Math.floor((nowMs - Date.parse(iso)) / 1000));
  if (s < 60) return "just now";
  if (s < 3600) return `${Math.floor(s / 60)} min ago`;
  if (s < 86400) return `${Math.floor(s / 3600)} h ago`;
  const d = Math.floor(s / 86400);
  return d === 1 ? "1 day ago" : `${d} days ago`;
}

/** A Windows account name suggestion from the child's name: first word, lowercase, letters and digits only. */
export function windowsUserName(childName: string): string {
  const first = childName.trim().split(/\s+/)[0] ?? "";
  return first.normalize("NFD").replace(/[^A-Za-z0-9]/g, "").toLowerCase().slice(0, 20) || "child";
}

/** SMS commands the parent can pick (docs/specs/SHARED_RULES.md section 1). */
export const SMS_CHOICES = ["LOCK", "UNLOCK", "BEDTIME", "BONUS", "DATA_ADD", "DATA_ON", "DATA_OFF", "STATUS"] as const;
export type SmsChoice = (typeof SMS_CHOICES)[number];
export const SMS_LABELS: Record<SmsChoice, string> = {
  LOCK: "Lock", UNLOCK: "Unlock", BEDTIME: "Bedtime", BONUS: "Bonus minutes",
  DATA_ADD: "Add data (MB)", DATA_ON: "Data on", DATA_OFF: "Data off", STATUS: "Status",
};

/** The SMS words between "NOVRIN" and the code, e.g. "BONUS 30" or "DATA +50". */
export function smsBody(choice: string, amount: string): { ok: true; body: string } | { ok: false; error: string } {
  const n = /^\d{1,6}$/.test(amount.trim()) ? Number(amount.trim()) : NaN;
  switch (choice) {
    case "LOCK": case "UNLOCK": case "BEDTIME": case "STATUS": return { ok: true, body: choice };
    case "DATA_ON": return { ok: true, body: "DATA ON" };
    case "DATA_OFF": return { ok: true, body: "DATA OFF" };
    case "BONUS":
      return n >= 1 && n <= 240 ? { ok: true, body: `BONUS ${n}` } : { ok: false, error: "Bonus time must be 1 to 240 minutes." };
    case "DATA_ADD":
      return n >= 1 && n <= 2048 ? { ok: true, body: `DATA +${n}` } : { ok: false, error: "Extra data must be 1 to 2048 MB." };
    default: return { ok: false, error: "Choose a command." };
  }
}

/** Status changes a parent can make from the device page. */
export const OWNER_ACTIONS = ["lost", "retired"] as const;
export type OwnerAction = (typeof OWNER_ACTIONS)[number];
export const isOwnerAction = (s: string): s is OwnerAction => (OWNER_ACTIONS as readonly string[]).includes(s);

/** Short description of a command for the history list. */
export function describeCommand(kind: string, payload: Record<string, unknown>): string {
  switch (kind) {
    case "lock": return "Lock";
    case "unlock": return "Unlock";
    case "bedtime": return payload.on ? "Bedtime on" : "Bedtime off";
    case "bonus": return `Bonus ${payload.minutes} min`;
    case "data": return payload.mode === "add" ? `Add ${payload.mb} MB data` : payload.mode === "on" ? "Data on" : "Data off";
    case "apply_rules": return "Refresh rules";
    case "status": return "Ask for status";
    case "setup_mode": return payload.minutes === 0 ? "End setup mode" : `Setup mode ${payload.minutes} min`;
    case "release": return "Removed Novrin";
    case "locate": return "Locate";
    default: return kind;
  }
}

/**
 * What to tell the parent about a device's protections, from its last heartbeat (DEVICE_SYNC.md section 3).
 * null when there is nothing to say: not reported (older app, Windows for now) or the device is not in use.
 */
export function protectionNote(d: { owner_status: string; protected: boolean | null; released?: boolean }): { ok: boolean; text: string } | null {
  if (d.released) return null;
  if (d.protected === null || (d.owner_status !== "active" && d.owner_status !== "lost")) return null;
  if (d.protected) return { ok: true, text: "Protected: the app cannot be uninstalled." };
  return {
    ok: false,
    text: "Not protected: this phone was not set up with a factory reset and the QR code, so the app can be uninstalled and the controls do not work. Set it up again from Add a device.",
  };
}

export type Tone = "ok" | "warn" | "danger" | "muted";

/**
 * A one-word health line for a device at a glance (home page): its status, and for an active device whether it checked in during the last day.
 * `released`: its "Remove Novrin" (release) command is done, so Novrin no longer looks after it.
 */
export function deviceHealth(d: { owner_status: string; last_seen: string | null; released?: boolean }, nowMs: number): { tone: Tone; label: string } {
  if (d.owner_status === "retired") return { tone: "muted", label: "Retired" };
  if (d.released) return { tone: "muted", label: "Removed" };
  if (d.owner_status === "lost") return { tone: "danger", label: "Lost" };
  if (d.owner_status !== "active") return { tone: "warn", label: STATUS_LABELS[d.owner_status] ?? d.owner_status };
  if (!d.last_seen) return { tone: "warn", label: "Not connected yet" };
  return nowMs - Date.parse(d.last_seen) < 86_400_000 ? { tone: "ok", label: "Active" } : { tone: "warn", label: "Not seen recently" };
}

/** Ids of devices whose release command is done, from rows of `command` (kind "release", status "done"). */
export function releasedIds(rows: { device_id: string }[] | null): Set<string> {
  return new Set((rows ?? []).map((r) => r.device_id));
}

/** "Last seen here 5 min ago (within 30 m)" for a device's last Locate answer; no bracket when accuracy is unknown. */
export function locationText(loc: { at: string; accuracy_m: number | null }, nowMs: number): string {
  const within = loc.accuracy_m === null ? "" : ` (within ${Math.max(1, Math.round(loc.accuracy_m))} m)`;
  return `Last seen here ${relativeTime(loc.at, nowMs)}${within}`;
}

/** OpenStreetMap with a pin at the point, zoomed to street level. */
export function mapUrl(lat: number, lng: number): string {
  return `https://www.openstreetmap.org/?mlat=${lat}&mlon=${lng}#map=17/${lat}/${lng}`;
}

/**
 * The device to give a new code to instead of adding another one: the newest of this child's devices of this platform
 * that is still waiting to be set up and was never linked. Rows are the child's devices. null when there is none.
 */
export function reusablePendingDevice(
  rows: { id: string; platform: string; owner_status: string; auth_user_id: string | null; created_at: string }[],
  platform: string,
): string | null {
  const waiting = rows.filter((d) => d.platform === platform && d.owner_status === "pending" && d.auth_user_id === null);
  waiting.sort((a, b) => Date.parse(b.created_at) - Date.parse(a.created_at));
  return waiting[0]?.id ?? null;
}

/** "Expires in 29 min", "Expires in less than a minute", or null once expired (or the time is unknown). */
export function expiresIn(expiresAtMs: number, nowMs: number): string | null {
  const ms = expiresAtMs - nowMs;
  if (!(ms > 0)) return null;
  const min = Math.floor(ms / 60_000);
  return min < 1 ? "Expires in less than a minute" : `Expires in ${min} min`;
}

/** The one PowerShell line that installs Novrin Kids on a Windows laptop (docs/WINDOWS_INSTALL.md), code filled in. */
export function windowsInstallLine(childUser: string, code: string): string {
  return `powershell -ExecutionPolicy Bypass -File .\\Install-NovrinKids.ps1 -ChildUser "${childUser}" -EnrolCode "${formatEnrolCode(code)}"`;
}

/** Whether the code screen shows: a code exists and the parent has not closed that very code (a re-used device gets a new code under the same device id). */
export function codeScreenVisible(code: string | undefined, dismissedCode: string | undefined): boolean {
  return !!code && code !== dismissedCode;
}

/**
 * One link check at a time: calling the returned function while the previous check is still running does nothing
 * (returns false). Otherwise it runs `check` and passes a settled result to `onResult`.
 */
export function singleFlight<T>(check: () => Promise<T>, onResult: (r: T) => void): () => Promise<boolean> {
  let busy = false;
  return async () => {
    if (busy) return false;
    busy = true;
    try { onResult(await check()); } finally { busy = false; }
    return true;
  };
}

/** Shown when the browser could not reach the website at all. */
export const OFFLINE_TEXT = "Could not connect. Check your internet connection and try again.";

/**
 * A plain sentence for an error from a setup-code request (RPC create_enrolment_code / renew_enrolment_code, or the
 * device lookup before it). Never passes database text through.
 */
export function enrolErrorText(err: { message?: string; code?: string } | null | undefined): string {
  const msg = `${err?.message ?? ""}`.toLowerCase();
  const code = err?.code ?? "";
  if (msg.includes("not your child")) return "This child is not in your family any more. Refresh the page and choose the child again.";
  if (msg.includes("already enrolled")) return "This device is already set up, or was removed. Refresh the page to see it.";
  if (code === "PGRST301" || code === "PGRST303" || msg.includes("jwt")) return "You have been signed out. Sign in again, then try again.";
  if (msg.includes("fetch failed") || msg.includes("network") || msg.includes("timeout") || msg.includes("econn"))
    return OFFLINE_TEXT;
  return "Could not make a setup code. Please try again in a minute.";
}
