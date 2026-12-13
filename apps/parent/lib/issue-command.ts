import "server-only";
import type { requireParent } from "@/lib/dal";
import { buildPayload, byteaToBytes, signCommand } from "@/lib/commands";
import type { Json } from "@/lib/database.types";

type Client = Awaited<ReturnType<typeof requireParent>>["supabase"];

/** Command kinds and payloads from docs/specs/DEVICE_SYNC.md section 4 (expires_at is added when issuing). */
export type CommandKind = "lock" | "unlock" | "bedtime" | "bonus" | "data" | "apply_rules" | "status" | "setup_mode" | "release" | "locate";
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
  if (childIds.length === 0) return true;
  try {
    const { data, error } = await supabase.from("device").select("id").in("child_id", childIds).eq("owner_status", "active");
    if (error) return false;
    const results = await Promise.allSettled(data.map((d) => issueCommand(supabase, d.id, kind, input)));
    return results.every((r) => r.status === "fulfilled");
  } catch {
    return false;
  }
}
