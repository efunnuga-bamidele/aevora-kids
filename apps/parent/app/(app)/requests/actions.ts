"use server";
import { redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { approvalCommand, parseDecision } from "@/lib/requests";
import { issueToActiveDevices } from "@/lib/issue-command";

/**
 * Approves or denies a pending request. The decision is recorded first; approving more_time / more_data then
 * sends a bonus / data-add command to each active device of the child. If that fails the request goes back to pending.
 */
export async function decideRequest(form: FormData): Promise<void> {
  const { supabase, parent } = await requireParent();
  const d = parseDecision(form);
  if (!d) redirect("/requests?notice=error");

  // Only a still-pending request changes, so a double tap or a second parent cannot decide it twice.
  const { data: row, error } = await supabase.from("request")
    .update({ status: d.status, decided_by: parent.id, decided_at: new Date().toISOString() })
    .eq("id", d.id).eq("status", "pending")
    .select("child_id, kind, detail").maybeSingle();
  if (error) redirect("/requests?notice=error");
  if (!row) redirect("/requests?notice=already");
  if (d.status === "denied") redirect("/requests?notice=denied");

  const cmd = approvalCommand(row.kind, row.detail);
  const ok = cmd ? await issueToActiveDevices(supabase, [row.child_id], cmd.kind, cmd.input) : true;
  if (!ok) {
    // Nothing (or not everything) was queued: put the request back so the parent can try again.
    await supabase.from("request").update({ status: "pending", decided_by: null, decided_at: null })
      .eq("id", d.id).eq("status", "approved");
    redirect("/requests?notice=send_failed");
  }
  redirect("/requests?notice=approved");
}
