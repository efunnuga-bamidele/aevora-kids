// Pure decision for enrol-device (no I/O), so the security rules can be read and reasoned about on their own.
// See docs/specs/DEVICE_SYNC.md section 1.

/** The code row that matched the hash and platform, and its device, as read before anything is changed. */
export interface CodeState {
  expiresAt: string;            // device_enrolment.expires_at
  usedAt: string | null;        // device_enrolment.used_at
  ownerStatus: string;          // device.owner_status
  authUserId: string | null;    // device.auth_user_id
  lastSeen: string | null;      // device.last_seen (set only by device_heartbeat, i.e. once the device has synced)
}

/**
 * - "enrol": a fresh code for a pending device: claim the code, create the device's auth user, activate.
 * - "resume": the same code again after a reply that never arrived (timeout, dropped Wi-Fi). Allowed only while
 *   the code is still inside its original 30 minutes and the device it activated has never synced: a fresh password
 *   is issued for that device's auth user. A device that has synced, a retired or lost one, or an expired code
 *   never qualifies, so the code cannot be used to take over a working device.
 * - "bad_code": anything else (counted as a failed attempt by the caller).
 */
export type Decision = "enrol" | "resume" | "bad_code";

export function decide(s: CodeState | null, now: Date): Decision {
  if (!s) return "bad_code";
  if (!(Date.parse(s.expiresAt) > now.getTime())) return "bad_code";
  if (s.usedAt === null) {
    return s.ownerStatus === "pending" && s.authUserId === null ? "enrol" : "bad_code";
  }
  if (s.ownerStatus === "active" && s.authUserId !== null && s.lastSeen === null) return "resume";
  return "bad_code";
}

/** Spaces and dashes are ignored ("1234 5678", "1234-5678"); null unless exactly 8 digits remain. */
export function normaliseCode(raw: unknown): string | null {
  if (typeof raw !== "string") return null;
  const c = raw.replace(/[\s-]+/g, "");
  return /^\d{8}$/.test(c) ? c : null;
}
