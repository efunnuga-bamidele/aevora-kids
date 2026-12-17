// Pure decision for enrol-device (no I/O), so the security rules can be read and reasoned about on their own.
// See docs/specs/DEVICE_SYNC.md section 1. Tests: decide.test.ts (node --experimental-strip-types --test).

/** How long after a code is used the same code may finish a lost enrolment ("resume", "in_progress"). */
export const RESUME_WINDOW_MS = 5 * 60_000;

/** The code row that matched the hash and platform, and its device, as read before anything is changed. */
export interface CodeState {
  expiresAt: string;            // device_enrolment.expires_at
  usedAt: string | null;        // device_enrolment.used_at
  ownerStatus: string;          // device.owner_status
  authUserId: string | null;    // device.auth_user_id
  lastSeen: string | null;      // device.last_seen (set only by device_heartbeat, i.e. once the device has synced)
  /** last_sign_in_at of the device's auth user; null when it has none or has never signed in. A device signs in
   *  before its first heartbeat, so this closes most of the gap before last_seen is set. */
  lastSignInAt: string | null;
}

/**
 * - "enrol": a fresh code for a pending device: claim the code, create the device's auth user, activate.
 * - "resume": the same code again after a reply that never arrived (timeout, dropped Wi-Fi). Allowed only while
 *   the code is inside its original 30 minutes, at most [RESUME_WINDOW_MS] after it was used, and the device it
 *   activated has never signed in nor synced: a fresh password is issued for that device's auth user. A device
 *   that has signed in or synced, a retired or lost one, an expired code or one used too long ago never
 *   qualifies, so the code cannot be used to take over a working device.
 * - "in_progress": the code was just claimed by another request that has not finished (device still pending,
 *   no auth user). Answered as a server error, which both clients retry, and not counted as a failed attempt.
 * - "bad_code": anything else (counted as a failed attempt by the caller).
 */
export type Decision = "enrol" | "resume" | "in_progress" | "bad_code";

export function decide(s: CodeState | null, now: Date): Decision {
  if (!s) return "bad_code";
  const t = now.getTime();
  if (!(Date.parse(s.expiresAt) > t)) return "bad_code";       // also refuses an unreadable expiry
  if (s.usedAt === null) {
    return s.ownerStatus === "pending" && s.authUserId === null ? "enrol" : "bad_code";
  }
  if (!(t - Date.parse(s.usedAt) <= RESUME_WINDOW_MS)) return "bad_code";   // also refuses an unreadable used_at
  if (s.ownerStatus === "pending" && s.authUserId === null) return "in_progress";
  if (s.ownerStatus === "active" && s.authUserId !== null && s.lastSeen === null && s.lastSignInAt === null) {
    return "resume";
  }
  return "bad_code";
}

/**
 * The sign-in email of a device's auth user, unique per enrolment attempt so a user left behind by an earlier failed
 * attempt (created server-side but reported as an error) can never block the device. `rand` is 4 random bytes.
 * Clients only store and replay the address; none parses it.
 */
export function deviceEmail(deviceId: string, rand: Uint8Array): string {
  const hex = Array.from(rand, (b) => b.toString(16).padStart(2, "0")).join("");
  return `device-${deviceId}.${hex}@devices.novrin.invalid`;
}

/** Spaces and dashes are ignored ("1234 5678", "1234-5678"); null unless exactly 8 digits remain. */
export function normaliseCode(raw: unknown): string | null {
  if (typeof raw !== "string") return null;
  const c = raw.replace(/[\s-]+/g, "");
  return /^\d{8}$/.test(c) ? c : null;
}
