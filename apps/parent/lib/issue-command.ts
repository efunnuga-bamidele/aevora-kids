import "server-only";
import type { requireParent } from "@/lib/dal";
import { buildPayload, byteaToBytes, signCommand } from "@/lib/commands";
import type { Json } from "@/lib/database.types";

type Client = Awaited<ReturnType<typeof requireParent>>["supabase"];

/** Command kinds and payloads from docs/specs/DEVICE_SYNC.md section 4 (expires_at is added when issuing). */
export type CommandKind = "lock" | "unlock" | "bedtime" | "bonus" | "data" | "apply_rules" | "status" | "setup_mode" | "release" | "locate" | "approve_install";
export type CommandInput = Record<string, string | number | boolean>;

/** Signs and queues one command for one device (DEVICE_SYNC.md section 4). Throws if it cannot. */
export async function issueCommand(supabase: Client, deviceId: string, kind: CommandKind, input: CommandInput): Promise<void> {
  const asText = Object.fromEntries(Object.entries(input).map(([k, v]) => [k, String(v)]));
  const built = buildPayload(kind, asText, new Date());
  if (!built.ok) throw new Error(built.error);
  const { data: secret, error: sErr } = await supabase.from("device_secret").select("command_key").eq("device_id", deviceId).maybeSingle();
  if (sErr || !secret) throw new Error("no command key for device");
  const cmd = { id: crypto.randomUUID(), device_id: deviceId, kind, payload: built.payload };
  const signature = signCommand(byteaToBytes(secret.command_key), cmd);
  const { error } = await supabase.from("command").insert({ ...cmd, payload: cmd.payload as Json, signature });
  if (error) throw new Error("could not queue command");
}

/**
 * Issues a command to every active device (owner_status = 'active') of the given children.
 * Returns true if every device got it (or there are none), false if any failed; never throws.
 */
export async function issueToActiveDevices(supabase: Client, childIds: string[], kind: CommandKind, input: CommandInput): Promise<boolean> {
  return (await issueToActiveDevicesExcept(supabase, childIds, kind, input, [])).ok;
}

/**
 * Like issueToActiveDevices, but skips the devices in `skip`, and with `platform` only sends to devices of that kind
 * (e.g. approve_install, which only Android runs). `ok` is true if every device it tried got the command (or none was
 * left), `sent` lists the ones that did; `none` is set when the child has no such active device at all. Never throws.
 */
export async function issueToActiveDevicesExcept(
  supabase: Client, childIds: string[], kind: CommandKind, input: CommandInput, skip: readonly string[], platform?: "android",
): Promise<{ ok: boolean; sent: string[]; none?: true }> {
  if (childIds.length === 0) return { ok: true, sent: [] };
  try {
    const active = supabase.from("device").select("id").in("child_id", childIds).eq("owner_status", "active");
    const { data, error } = await (platform ? active.eq("platform", platform) : active);
    if (error) return { ok: false, sent: [] };
    if (platform && data.length === 0) return { ok: true, sent: [], none: true };
    const todo = data.filter((d) => !skip.includes(d.id));
    const results = await Promise.allSettled(todo.map((d) => issueCommand(supabase, d.id, kind, input)));
    return { ok: results.every((r) => r.status === "fulfilled"), sent: todo.filter((_, i) => results[i].status === "fulfilled").map((d) => d.id) };
  } catch {
    return { ok: false, sent: [] };
  }
}
