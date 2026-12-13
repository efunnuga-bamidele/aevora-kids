import "server-only";
import type { requireParent } from "@/lib/dal";

type Client = Awaited<ReturnType<typeof requireParent>>["supabase"];

/** Command kinds and payloads from docs/specs/DEVICE_SYNC.md section 4 (expires_at is added when issuing). */
export type CommandKind = "lock" | "unlock" | "bedtime" | "bonus" | "data" | "apply_rules" | "status";
export type CommandInput = Record<string, string | number | boolean>;

/**
 * Signs and queues one command for one device.
 *
 * TODO(slice2 merge): replace this body with a call into lib/commands.ts (command signing, built on the
 * slice2/parent-devices branch). Until then it always throws, and every caller treats that as "devices will be
 * updated when connected".
 */
export async function issueCommand(supabase: Client, deviceId: string, kind: CommandKind, input: CommandInput): Promise<void> {
  void supabase; void deviceId; void kind; void input;
  throw new Error("commands not available yet");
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
