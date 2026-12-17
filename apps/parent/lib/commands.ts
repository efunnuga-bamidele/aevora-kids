// Signed device commands (docs/specs/DEVICE_SYNC.md section 4). TypeScript port of the command part of
// shared/reference/rules.mjs; must pass every `sign` case in shared/test-vectors/commands.json (tests/commands.test.ts).
// Server only: uses node:crypto and is handed the device's command_key. Never import this from a Client Component.
import "server-only";
import crypto from "node:crypto";

export const COMMAND_KINDS = ["lock", "unlock", "bedtime", "bonus", "data", "apply_rules", "status", "setup_mode", "release", "locate", "approve_install"] as const;
export type CommandKind = (typeof COMMAND_KINDS)[number];
export type PayloadValue = string | number | boolean;
export type Payload = Record<string, PayloadValue>;
export type Command = { id: string; device_id: string; kind: string; payload: Payload };

/** How long a device will accept a command after the parent sends it. */
export const COMMAND_TTL_MS = 24 * 60 * 60 * 1000;

/** JSON object with keys sorted by code point, no whitespace, JSON.stringify escaping. Values: string, integer, boolean. */
export function canonicalPayload(payload: Payload): string {
  const keys = Object.keys(payload).sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  return "{" + keys.map((k) => {
    const v = payload[k];
    if (!(typeof v === "string" || typeof v === "boolean" || (typeof v === "number" && Number.isInteger(v))))
      throw new TypeError(`payload value for ${k} must be a string, integer or boolean`);
    return JSON.stringify(k) + ":" + JSON.stringify(v);
  }).join(",") + "}";
}

export function commandMessage(cmd: Command): string {
  return ["novrin-command-v1", cmd.id, cmd.device_id, cmd.kind, canonicalPayload(cmd.payload)].join("\n");
}

/** Lowercase hex HMAC-SHA256 of the command message, keyed with the device's command_key bytes. */
export function signCommand(keyBytes: Uint8Array, cmd: Command): string {
  return crypto.createHmac("sha256", keyBytes).update(commandMessage(cmd), "utf8").digest("hex");
}

/** UTC time as YYYY-MM-DDTHH:MM:SSZ (no milliseconds), the only form devices accept for expires_at. */
export function formatExpiry(d: Date): string {
  return d.toISOString().replace(/\.\d{3}Z$/, "Z");
}

export type PayloadResult = { ok: true; payload: Payload } | { ok: false; error: string };

const isKind = (k: string): k is CommandKind => (COMMAND_KINDS as readonly string[]).includes(k);

/** An Android package name, as the phone checks it (DEVICE_SYNC.md section 4, approve_install). */
export const isPackageName = (s: string) => s.length <= 255 && /^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+$/.test(s);

/** The app a child named, as the phone checks it: 1-100 characters, not blank, no control characters. */
const isAppName = (s: string) => s.length >= 1 && s.length <= 100 && !/^\s*$/.test(s) && ![...s].some((c) => c < " " || c === "\u007f");

/** Whole number from a form field, or NaN. */
function int(s: string | undefined): number {
  const t = (s ?? "").trim();
  return /^\d{1,6}$/.test(t) ? Number(t) : NaN;
}

/**
 * The payload for a command from the parent's form fields, with expires_at = now + 24 h.
 * Fields: bedtime `on` ("true"|"false"); bonus `minutes` (1-240); data `mode` (on|off|add) and `mb` (1-2048, add only);
 * setup_mode `minutes` (0-240, 0 ends setup mode now); approve_install `app_name` (1-100 characters), `minutes` (1-240) and
 * optional `package` (an Android package name; Android only, the phone lifts its install block for that long). lock, unlock, apply_rules, status, release and locate take no fields:
 * their payload is only expires_at (release must carry no other key, or the phone refuses it).
 */
export function buildPayload(kind: string, input: Record<string, string | undefined>, now: Date): PayloadResult {
  if (!isKind(kind)) return { ok: false, error: "Unknown command." };
  const expires_at = formatExpiry(new Date(now.getTime() + COMMAND_TTL_MS));
  switch (kind) {
    case "bedtime":
      if (input.on !== "true" && input.on !== "false") return { ok: false, error: "Choose bedtime on or off." };
      return { ok: true, payload: { on: input.on === "true", expires_at } };
    case "bonus": {
      const minutes = int(input.minutes);
      if (!(minutes >= 1 && minutes <= 240)) return { ok: false, error: "Bonus time must be 1 to 240 minutes." };
      return { ok: true, payload: { minutes, expires_at } };
    }
    case "setup_mode": {
      const minutes = int(input.minutes);
      if (!(minutes >= 0 && minutes <= 240)) return { ok: false, error: "Setup mode must be 0 to 240 minutes." };
      return { ok: true, payload: { minutes, expires_at } };
    }
    case "data": {
      if (input.mode === "on" || input.mode === "off") return { ok: true, payload: { mode: input.mode, expires_at } };
      if (input.mode !== "add") return { ok: false, error: "Choose data on, off or add." };
      const mb = int(input.mb);
      if (!(mb >= 1 && mb <= 2048)) return { ok: false, error: "Extra data must be 1 to 2048 MB." };
      return { ok: true, payload: { mode: "add", mb, expires_at } };
    }
    case "approve_install": {
      const app_name = input.app_name ?? "";
      if (!isAppName(app_name)) return { ok: false, error: "The app name must be 1 to 100 characters." };
      const minutes = int(input.minutes);
      if (!(minutes >= 1 && minutes <= 240)) return { ok: false, error: "The install window must be 1 to 240 minutes." };
      const pkg = input.package;
      if (pkg === undefined) return { ok: true, payload: { app_name, minutes, expires_at } };
      if (!isPackageName(pkg)) return { ok: false, error: "That is not an Android app id." };
      return { ok: true, payload: { app_name, minutes, package: pkg, expires_at } };
    }
    default:
      return { ok: true, payload: { expires_at } };
  }
}

/** Bytes of a PostgREST bytea value, which arrives as "\x<hex>". */
export function byteaToBytes(value: string): Uint8Array {
  const m = /^\\x((?:[0-9a-f]{2})*)$/i.exec(value);
  if (!m) throw new Error("not a bytea hex string");
  return Uint8Array.from(Buffer.from(m[1], "hex"));
}
