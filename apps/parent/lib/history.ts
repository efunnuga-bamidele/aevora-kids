// Pure helpers for the Commands and Messages pages: plain words for what was sent to a device and what came in.
// No I/O, so they are unit-tested (tests/history.test.ts) and safe to import anywhere.

import type { Tone } from "@/lib/devices";

/** How many rows a history page shows before "Show older". */
export const PAGE_SIZE = 50;

/** "phone", "laptop" or "iPad": how a parent calls the device. */
export function deviceNoun(platform: string | undefined): string {
  return platform === "windows" ? "laptop" : platform === "ipad" ? "iPad" : platform === "android" ? "phone" : "device";
}

const num = (v: unknown): number | null => (typeof v === "number" && Number.isInteger(v) ? v : null);

/**
 * What a command did, in the past tense, e.g. "Locked the phone", "Added 30 fun minutes", "Turned mobile data off".
 * Payloads follow DEVICE_SYNC.md section 4; anything unexpected falls back to a general sentence, never raw JSON.
 */
export function commandSentence(kind: string, payload: unknown, platform?: string): string {
  const p = payload && typeof payload === "object" && !Array.isArray(payload) ? (payload as Record<string, unknown>) : {};
  const the = `the ${deviceNoun(platform)}`;
  switch (kind) {
    case "lock": return `Locked ${the}`;
    case "unlock": return `Unlocked ${the}`;
    case "bedtime": return p.on === true ? "Turned bedtime on" : p.on === false ? "Turned bedtime off" : "Changed bedtime";
    case "bonus": {
      const m = num(p.minutes);
      return m === null ? "Added fun minutes" : `Added ${m} fun ${m === 1 ? "minute" : "minutes"}`;
    }
    case "data": {
      if (p.mode === "on") return "Turned mobile data on";
      if (p.mode === "off") return "Turned mobile data off";
      const mb = num(p.mb);
      return mb === null ? "Added mobile data" : `Added ${mb} MB of mobile data`;
    }
    case "apply_rules": return `Sent the latest rules to ${the}`;
    case "status": return `Asked ${the} for an update`;
    case "setup_mode": {
      const m = num(p.minutes);
      if (m === 0) return "Ended setup mode";
      return m === null ? "Turned on setup mode" : `Turned on setup mode for ${m} ${m === 1 ? "minute" : "minutes"}`;
    }
    case "release": return `Removed Novrin from ${the}`;
    case "locate": return `Asked where ${the} is`;
    case "approve_install": return "Allowed an app to be installed";
    default: return `Sent an instruction to ${the}`;
  }
}

/**
 * The state of a command in plain words. A command still waiting after its expires_at will be refused by the device
 * (DEVICE_SYNC.md section 4), so it says so instead of "waiting".
 */
export function commandStatus(status: string, payload: unknown, nowMs: number): { label: string; tone: Tone } {
  switch (status) {
    case "queued": {
      const exp = payload && typeof payload === "object" ? (payload as Record<string, unknown>).expires_at : undefined;
      const expMs = typeof exp === "string" ? Date.parse(exp) : NaN;
      if (expMs <= nowMs) return { label: "Too late: the device was offline for a day", tone: "muted" };
      return { label: "Waiting for the device to come online", tone: "warn" };
    }
    case "delivered": return { label: "The device got it", tone: "ok" };
    case "done": return { label: "Done", tone: "ok" };
    case "failed": return { label: "The device could not do it", tone: "danger" };
    default: return { label: "Unknown", tone: "muted" };
  }
}

/** The state of a text-message (SMS) command the phone received. */
export function smsStatus(codeOk: boolean): { label: string; tone: Tone } {
  return codeOk ? { label: "Code accepted", tone: "ok" } : { label: "Wrong code, ignored", tone: "danger" };
}

const MEDIA_LABELS: Record<string, string> = { photo: "Photo", voice: "Voice note", video: "Video", document: "Document", other: "Attachment" };

/** "Photo", "Voice note", … for a message's media_kind; null when the message has no media. */
export function mediaLabel(kind: string | null): string | null {
  if (!kind) return null;
  return MEDIA_LABELS[kind] ?? "Attachment";
}

/** Messages longer than this show a preview and a "Show more" toggle. */
export const PREVIEW_CHARS = 280;

/** The start of a long text, cut at a word where possible, or null when the whole text is short enough to show. */
export function textPreview(text: string, max = PREVIEW_CHARS): string | null {
  if (text.length <= max) return null;
  const cut = text.slice(0, max);
  const space = cut.lastIndexOf(" ");
  return `${(space > max * 0.6 ? cut.slice(0, space) : cut).trimEnd()}…`;
}

const ISO_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,6})?(Z|[+-]\d{2}:\d{2})$/;

/** The "before" search parameter as a timestamp to page back from, or null when it is missing or not a timestamp. */
export function parseBefore(v: string | string[] | undefined): string | null {
  const s = Array.isArray(v) ? v[0] : v;
  return s && ISO_RE.test(s) && !Number.isNaN(Date.parse(s)) ? s : null;
}

/** A history page's link with an optional child filter and page-back point, e.g. "/commands?child=…&before=…". */
export function historyHref(path: string, child: string | null, before: string | null): string {
  const q = new URLSearchParams({ ...(child ? { child } : {}), ...(before ? { before } : {}) }).toString();
  return q ? `${path}?${q}` : path;
}
