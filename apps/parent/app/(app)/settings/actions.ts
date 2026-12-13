"use server";
import { redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { parseParentPhone } from "@/lib/parent-numbers";
import { UUID_RE } from "@/lib/requests";
import { issueToActiveDevices } from "@/lib/issue-command";
import { changed } from "@/lib/notices";
import type { ActionState } from "@/components/ActionForm";

type Client = Awaited<ReturnType<typeof requireParent>>["supabase"];

/** Phones read parent_number when they sync rules, so every active device in the family is told to re-sync. */
async function tellFamilyDevices(supabase: Client): Promise<boolean> {
  const { data, error } = await supabase.from("child").select("id");
  return !error && (await issueToActiveDevices(supabase, data.map((c) => c.id), "apply_rules", {}));
}

export async function addParentNumber(_prev: ActionState, form: FormData): Promise<ActionState> {
  const { supabase, parent } = await requireParent();
  const parsed = parseParentPhone(String(form.get("phone") ?? ""));
  if (!parsed.ok) return { errors: { phone: parsed.error } };
  const { error } = await supabase.from("parent_number")
    .insert({ family_id: parent.family_id, phone: parsed.phone, can_send_sms_commands: form.get("can_send_sms_commands") === "on" });
  if (error?.code === "23505") return { errors: { phone: "That number is already on the list." } };
  if (error) return { errors: { form: "Could not add the number. Please try again." } };
  redirect(`/settings?notice=${changed("saved", await tellFamilyDevices(supabase))}`);
}

/** Form fields: id, and for a toggle `can_send` = on | off. */
export async function setSmsCommands(form: FormData): Promise<void> {
  const { supabase, parent } = await requireParent();
  const id = String(form.get("id") ?? "");
  const can = String(form.get("can_send") ?? "");
  if (!UUID_RE.test(id) || (can !== "on" && can !== "off")) redirect("/settings?notice=error");
  const { error } = await supabase.from("parent_number").update({ can_send_sms_commands: can === "on" }).eq("id", id).eq("family_id", parent.family_id);
  if (error) redirect("/settings?notice=error");
  redirect(`/settings?notice=${changed("saved", await tellFamilyDevices(supabase))}`);
}

export async function removeParentNumber(form: FormData): Promise<void> {
  const { supabase, parent } = await requireParent();
  const id = String(form.get("id") ?? "");
  if (!UUID_RE.test(id)) redirect("/settings?notice=error");
  const { error } = await supabase.from("parent_number").delete().eq("id", id).eq("family_id", parent.family_id);
  if (error) redirect("/settings?notice=error");
  redirect(`/settings?notice=${changed("removed", await tellFamilyDevices(supabase))}`);
}
