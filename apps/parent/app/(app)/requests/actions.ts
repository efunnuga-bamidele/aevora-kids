"use server";
import { redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { approvalCommand, parseDecision } from "@/lib/requests";
import { issueToActiveDevices } from "@/lib/issue-command";
import { changed } from "@/lib/notices";

/**
 * Approves or denies a pending request. The decision is recorded first; approving more_time / more_data then
 * sends a bonus / data-add command to each active device of the child. If that fails the decision still stands.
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
  redirect(`/requests?notice=${changed("approved", ok)}`);
}
