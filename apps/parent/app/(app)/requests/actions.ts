"use server";
import { redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { ANDROID_ONLY_APPROVALS, approvalCommand, parseDecision, SENT_TO, sentTo } from "@/lib/requests";
import { issueToActiveDevicesExcept } from "@/lib/issue-command";

/**
 * Approves or denies a pending request. The decision is recorded first; approving more_time / more_data / install_app
 * then sends a bonus / data-add / approve_install command to each active device of the child that has not had it yet
 * (approve_install to Android phones only; with no phone the approval stands and the parent is told). If that fails the
 * request goes back to pending, with the devices that did get it recorded in detail.sent_to so trying again does not
 * send them a second bonus. Keep in step with the Android parent app's RequestsRepository.decide.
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
  const already = sentTo(row.detail);
  const androidOnly = cmd && ANDROID_ONLY_APPROVALS.includes(cmd.kind) ? "android" : undefined;
  // An install request whose name the phone would refuse has nothing to send: approved, and the parent is told.
  if (!cmd && row.kind === "install_app") redirect("/requests?notice=approved_nothing_to_send");
  const sent = cmd ? await issueToActiveDevicesExcept(supabase, [row.child_id], cmd.kind, cmd.input, already, androidOnly) : null;
  if (sent && !sent.ok) {
    // Not everything was queued: put the request back so the parent can try again, remembering who already has it.
    const sentToNow = [...new Set([...already, ...sent.sent])];
    await supabase.from("request").update({ status: "pending", decided_by: null, decided_at: null, detail: { ...row.detail, [SENT_TO]: sentToNow } })
      .eq("id", d.id).eq("status", "approved");
    redirect("/requests?notice=send_failed");
  }
  if (sent?.none) redirect("/requests?notice=approved_no_phone");
  redirect("/requests?notice=approved");
}
