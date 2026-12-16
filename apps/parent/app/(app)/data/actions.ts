"use server";
import { redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { NETWORKS, parseDataRuleForm, planRuleSave, type Network, type StoredRule } from "@/lib/data-rules";
import { UUID_RE } from "@/lib/requests";
import { issueToActiveDevices } from "@/lib/issue-command";
import { changed } from "@/lib/notices";
import type { ActionState } from "@/components/ActionForm";

const back = (childId: string, network: string, notice: string, system: boolean) =>
  `/data?${new URLSearchParams({ child: childId, network, ...(system ? { system: "1" } : {}), notice })}`;

type Supabase = Awaited<ReturnType<typeof requireParent>>["supabase"];

/** Packages the child's phones have reported (device_app), or null if they could not be read. */
async function reportedPackages(supabase: Supabase, childId: string): Promise<Set<string> | null> {
  const devices = await supabase.from("device").select("id").eq("child_id", childId);
  if (devices.error) return null;
  const ids = devices.data.map((d) => d.id);
  if (ids.length === 0) return new Set();
  const apps = await supabase.from("device_app").select("package").in("device_id", ids);
  return apps.error ? null : new Set(apps.data.map((a) => a.package));
}

/**
 * Adds or replaces one data rule for a child (see planRuleSave), then tells the child's devices to re-sync rules.
 * An app picked from the list (field pick) must be one the child's phones reported.
 */
export async function saveDataRule(childId: string, _prev: ActionState, form: FormData): Promise<ActionState> {
  const { supabase } = await requireParent();
  if (!UUID_RE.test(childId)) return { errors: { form: "Choose a child first." } };
  const reported = String(form.get("pick") ?? "").trim() ? await reportedPackages(supabase, childId) : new Set<string>();
  if (!reported) return { errors: { form: "Could not save. Please try again." } };
  const parsed = parseDataRuleForm(form, reported);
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
  redirect(back(childId, v.network, changed("saved", ok), form.get("system") === "1"));
}

/** Removes one data rule (form fields: id, child_id, network, system), then tells the child's devices to re-sync rules. */
export async function removeDataRule(form: FormData): Promise<void> {
  const { supabase } = await requireParent();
  const id = String(form.get("id") ?? "");
  const childId = String(form.get("child_id") ?? "");
  const system = form.get("system") === "1";
  const network = NETWORKS.includes(form.get("network") as Network) ? String(form.get("network")) : "mobile";
  if (!UUID_RE.test(id) || !UUID_RE.test(childId)) redirect("/data?notice=error");

  const { error } = await supabase.from("data_rule").delete().eq("id", id).eq("child_id", childId);
  if (error) redirect(back(childId, network, "error", system));
  const ok = await issueToActiveDevices(supabase, [childId], "apply_rules", {});
  redirect(back(childId, network, changed("removed", ok), system));
}
