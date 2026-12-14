"use server";
import { redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { parseScheduleForm, patchSchedule, type ScheduleChange } from "@/lib/schedule-rules";
import { UUID_RE } from "@/lib/requests";
import { issueToActiveDevices } from "@/lib/issue-command";
import { changed } from "@/lib/notices";
import type { ActionState } from "@/components/ActionForm";

const back = (childId: string, notice: string, system: boolean) =>
  `/schedule?${new URLSearchParams({ child: childId, ...(system ? { system: "1" } : {}), notice })}`;

type Supabase = Awaited<ReturnType<typeof requireParent>>["supabase"];

/**
 * Writes one change (see patchSchedule) into the one rule_set column it belongs to, then tells the child's devices
 * to re-sync rules. Returns whether the devices were told, or the errors when nothing was saved.
 */
async function apply(supabase: Supabase, childId: string, change: ScheduleChange): Promise<{ ok: true; told: boolean } | { ok: false; errors: Record<string, string> }> {
  const { data, error } = await supabase.from("rule_set").select("modes, app_categories, daily_caps").eq("child_id", childId).maybeSingle();
  if (error) return { ok: false, errors: { form: "Could not save. Please try again." } };
  const plan = patchSchedule(data, change);
  if (!plan.ok) return plan;

  // Only the changed column is sent, so the others (device_controls belongs to Phone controls) stay as stored.
  const res = await supabase.from("rule_set").upsert({ child_id: childId, ...plan.patch }, { onConflict: "child_id" });
  if (res.error) return { ok: false, errors: { form: "Could not save. Nothing was changed; please try again." } };
  return { ok: true, told: await issueToActiveDevices(supabase, [childId], "apply_rules", {}) };
}

/** Saves fun time per day, a new time slot or an app's category for a child (see parseScheduleForm). */
export async function saveSchedule(childId: string, _prev: ActionState, form: FormData): Promise<ActionState> {
  const { supabase } = await requireParent();
  if (!UUID_RE.test(childId)) return { errors: { form: "Choose a child first." } };
  const parsed = parseScheduleForm(form);
  if (!parsed.ok) return { errors: parsed.errors };
  const r = await apply(supabase, childId, parsed.value);
  if (!r.ok) return { errors: r.errors };
  redirect(back(childId, changed("saved", r.told), form.get("system") === "1"));
}

/** Removes one time slot (form fields: change=remove_slot, kind, days, from, to) from a child's schedule. */
export async function removeSlot(childId: string, form: FormData): Promise<void> {
  const { supabase } = await requireParent();
  if (!UUID_RE.test(childId)) redirect("/schedule?notice=error");
  const parsed = parseScheduleForm(form);
  if (!parsed.ok || parsed.value.change !== "remove_slot") redirect(back(childId, "error", false));
  const r = await apply(supabase, childId, parsed.value);
  redirect(back(childId, r.ok ? changed("removed", r.told) : "error", false));
}
