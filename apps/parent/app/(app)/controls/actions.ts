"use server";
import { redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { parseControlForm, parseDeviceControls, patchFor, rawControls } from "@/lib/device-controls";
import { UUID_RE } from "@/lib/requests";
import { issueToActiveDevices } from "@/lib/issue-command";
import { changed } from "@/lib/notices";
import type { Json } from "@/lib/database.types";
import type { ActionState } from "@/components/ActionForm";

const back = (childId: string, notice: string, system: boolean) =>
  `/controls?${new URLSearchParams({ child: childId, ...(system ? { system: "1" } : {}), notice })}`;

/**
 * Saves one phone control for a child (see parseControlForm) into rule_set.device_controls, keeping every other
 * key as stored, then tells the child's devices to re-sync rules.
 */
export async function saveControl(childId: string, _prev: ActionState, form: FormData): Promise<ActionState> {
  const { supabase } = await requireParent();
  if (!UUID_RE.test(childId)) return { errors: { form: "Choose a child first." } };
  const parsed = parseControlForm(form);
  if (!parsed.ok) return { errors: parsed.errors };

  const { data, error } = await supabase.from("rule_set").select("device_controls").eq("child_id", childId).maybeSingle();
  if (error) return { errors: { form: "Could not save. Please try again." } };
  const current = rawControls(data?.device_controls);
  const plan = patchFor(parseDeviceControls(current), parsed.change);
  if (!plan.ok) return { errors: plan.errors };
  const next = { ...current, ...plan.patch };

  const res = await supabase.from("rule_set").upsert({ child_id: childId, device_controls: next as Json }, { onConflict: "child_id" });
  if (res.error) return { errors: { form: "Could not save. Nothing was changed; please try again." } };

  const ok = await issueToActiveDevices(supabase, [childId], "apply_rules", {});
  redirect(back(childId, changed("saved", ok), form.get("system") === "1"));
}
