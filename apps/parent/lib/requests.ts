// Pure helpers for the Requests page. No I/O, so it is unit-tested (tests/requests.test.ts).
import { isPackageName } from "@/lib/commands";

export const REQUEST_KINDS = ["more_time", "install_app", "skip_topic", "more_data", "reply_whatsapp"] as const;
export type RequestKind = (typeof REQUEST_KINDS)[number];

export const REQUEST_KIND_LABELS: Record<RequestKind, string> = {
  more_time: "More screen time",
  install_app: "Install an app",
  skip_topic: "Skip a topic",
  more_data: "More mobile data",
  reply_whatsapp: "Reply on WhatsApp",
};

export const kindLabel = (kind: string) => REQUEST_KIND_LABELS[kind as RequestKind] ?? kind;

type Detail = Record<string, unknown>;
const str = (v: unknown) => (typeof v === "string" && v.trim() ? v.trim() : null);
const int = (v: unknown) => (typeof v === "number" && Number.isInteger(v) ? v : typeof v === "string" && /^\d+$/.test(v) ? Number(v) : null);

/** The child's app name as the phone accepts it: control characters become spaces, at most 100 UTF-16 units. */
export function appName(v: unknown): string | null {
  let s = typeof v === "string" ? [...v].map((c) => (c < " " || c === "\u007f" ? " " : c)).join("").trim() : "";
  if (s.length > 100) s = s.slice(0, /[\ud800-\udbff]/.test(s[99]) ? 99 : 100).trim();
  return s || null;
}

/** Device command to send when a request is approved, or null if approval needs no command. */
export type ApprovalCommand =
  | { kind: "bonus"; input: { minutes: number } }
  | { kind: "data"; input: { mode: "add"; mb: number } }
  | { kind: "approve_install"; input: { app_name: string; minutes: number; package?: string } };

export const DEFAULT_BONUS_MINUTES = 30;
export const DEFAULT_BONUS_MB = 50;
/** How long an approved install keeps the phone's install block lifted. */
export const INSTALL_WINDOW_MINUTES = 60;

/** Kinds whose approval command only Android phones run (Windows refuses an unknown kind). */
export const ANDROID_ONLY_APPROVALS: readonly string[] = ["approve_install"];

/**
 * more_time -> `bonus` with detail.minutes (default 30), more_data -> `data add` with detail.mb (default 50),
 * install_app -> `approve_install` for detail.app_name for 60 minutes, with detail.package only when it is a valid
 * Android package name (no app name: no command). Amounts are kept inside what a device accepts (DEVICE_SYNC 4:
 * minutes 1-240, mb 1-2048).
 */
export function approvalCommand(kind: string, detail: Detail | null): ApprovalCommand | null {
  const clamp = (n: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, n));
  if (kind === "more_time") return { kind: "bonus", input: { minutes: clamp(int(detail?.minutes) ?? DEFAULT_BONUS_MINUTES, 1, 240) } };
  if (kind === "more_data") return { kind: "data", input: { mode: "add", mb: clamp(int(detail?.mb) ?? DEFAULT_BONUS_MB, 1, 2048) } };
  if (kind === "install_app") {
    const app_name = appName(detail?.app_name);
    if (!app_name) return null;
    const pkg = typeof detail?.package === "string" && isPackageName(detail.package) ? detail.package : null;
    return { kind: "approve_install", input: { app_name, minutes: INSTALL_WINDOW_MINUTES, ...(pkg ? { package: pkg } : {}) } };
  }
  return null;
}

/**
 * detail.sent_to: ids of the devices that already got this request's command on an approval that partly failed,
 * so trying again sends only to the rest. Never part of describeDetail or approvalCommand.
 * Kept in step with the Android parent app's domain/Requests.kt.
 */
export const SENT_TO = "sent_to";

export function sentTo(detail: Detail | null): string[] {
  const v = detail?.[SENT_TO];
  return Array.isArray(v) ? v.filter((x): x is string => typeof x === "string") : [];
}

/** The request's detail in plain words, e.g. "30 minutes · I finished my maths". */
export function describeDetail(kind: string, detail: Detail | null): string {
  const d = detail ?? {};
  const parts: string[] = [];
  const cmd = approvalCommand(kind, detail);
  const granted = cmd?.kind === "approve_install" ? undefined : cmd?.input;
  if (granted && "minutes" in granted) parts.push(`${granted.minutes} minutes`);
  if (granted && "mb" in granted) parts.push(`${granted.mb} MB`);
  const app = str(d.app_name) ?? str(d.app);
  if (app) parts.push(app);
  const topic = str(d.topic_title) ?? str(d.topic);
  if (topic) parts.push(topic);
  const contact = str(d.contact) ?? str(d.to);
  if (contact) parts.push(`to ${contact}`);
  const note = str(d.reason) ?? str(d.message) ?? str(d.note);
  if (note) parts.push(`“${note}”`);
  return parts.join(" · ");
}

/** "just now", "5 min ago", "3 h ago", "2 days ago". */
export function timeAgo(iso: string, now: Date): string {
  const s = Math.max(0, Math.floor((now.getTime() - new Date(iso).getTime()) / 1000));
  if (s < 60) return "just now";
  if (s < 3600) return `${Math.floor(s / 60)} min ago`;
  if (s < 86400) return `${Math.floor(s / 3600)} h ago`;
  const days = Math.floor(s / 86400);
  return days === 1 ? "1 day ago" : `${days} days ago`;
}

export const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The Approve/Deny form: fields id and decision (approve | deny). */
export function parseDecision(form: FormData): { id: string; status: "approved" | "denied" } | null {
  const id = String(form.get("id") ?? "");
  const decision = String(form.get("decision") ?? "");
  if (!UUID_RE.test(id) || (decision !== "approve" && decision !== "deny")) return null;
  return { id, status: decision === "approve" ? "approved" : "denied" };
}
