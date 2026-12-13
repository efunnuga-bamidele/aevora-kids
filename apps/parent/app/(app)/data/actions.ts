"use server";
import { redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { NETWORKS, parseDataRuleForm, planRuleSave, type Network, type StoredRule } from "@/lib/data-rules";
import { UUID_RE } from "@/lib/requests";
import { issueToActiveDevices } from "@/lib/issue-command";
import { changed } from "@/lib/notices";
import type { ActionState } from "@/components/ActionForm";

const back = (childId: string, network: string, notice: string) =>
  `/data?${new URLSearchParams({ child: childId, network, notice })}`;

/** Adds or replaces one data rule for a child (see planRuleSave), then tells the child's devices to re-sync rules. */
export async function saveDataRule(childId: string, _prev: ActionState, form: FormData): Promise<ActionState> {
  const { supabase } = await requireParent();
  if (!UUID_RE.test(childId)) return { errors: { form: "Choose a child first." } };
  const parsed = parseDataRuleForm(form);
  if (!parsed.ok) return { errors: parsed.errors };
  const v = parsed.value;

  const { data: existing, error } = await supabase.from("data_rule")
    .select("id, kind, network, app, on_date, weekday, limit_mb, time_window").eq("child_id", childId).eq("kind", v.kind);
  if (error) return { errors: { form: "Could not save. Please try again." } };
  const plan = planRuleSave(existing as StoredRule[], v);

  const res = plan.updateId
    ? await supabase.from("data_rule").update(v).eq("id", plan.updateId).eq("child_id", childId)
    : await supabase.from("data_rule").insert({ ...v, child_id: childId });
  if (res.error) return { errors: { form: "Could not save. Nothing was changed; please try again." } };
  if (plan.deleteIds.length) await supabase.from("data_rule").delete().in("id", plan.deleteIds).eq("child_id", childId);

  const ok = await issueToActiveDevices(supabase, [childId], "apply_rules", {});
  redirect(back(childId, v.network, changed("saved", ok)));
}

/** Removes one data rule (form fields: id, child_id, network), then tells the child's devices to re-sync rules. */
export async function removeDataRule(form: FormData): Promise<void> {
  const { supabase } = await requireParent();
  const id = String(form.get("id") ?? "");
  const childId = String(form.get("child_id") ?? "");
  const network = NETWORKS.includes(form.get("network") as Network) ? String(form.get("network")) : "mobile";
  if (!UUID_RE.test(id) || !UUID_RE.test(childId)) redirect("/data?notice=error");

  const { error } = await supabase.from("data_rule").delete().eq("id", id).eq("child_id", childId);
  if (error) redirect(back(childId, network, "error"));
  const ok = await issueToActiveDevices(supabase, [childId], "apply_rules", {});
  redirect(back(childId, network, changed("removed", ok)));
}
