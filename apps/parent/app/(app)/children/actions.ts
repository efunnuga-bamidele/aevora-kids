"use server";
import { redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { CURRENT_SESSION, CURRICULUM_ID, UUID_RE, parseChildForm } from "@/lib/child-form";
import type { ChildFormState } from "@/components/ChildForm";

/** Adds a child (childId null) or edits one. Also keeps the active 2026/2027 enrolment and its subjects in step. */
export async function saveChild(childId: string | null, _prev: ChildFormState, form: FormData): Promise<ChildFormState> {
  const { supabase } = await requireParent();
  const [levels, subjects] = await Promise.all([
    supabase.from("class_level").select("code"),
    supabase.from("subject").select("id, class_level, code, name, category, choose_group").eq("curriculum_id", CURRICULUM_ID),
  ]);
  if (levels.error || subjects.error) return { errors: { form: "Could not load the class list. Please try again." }, seq: _prev.seq + 1 };

  const values = {
    name: String(form.get("name") ?? ""), birth_year: String(form.get("birth_year") ?? ""),
    profile_type: String(form.get("profile_type") ?? ""), class_level: String(form.get("class_level") ?? ""),
    subjectIds: [...form.getAll("optional"), ...[...form.keys()].filter((k) => k.startsWith("pick_")).flatMap((k) => form.getAll(k))].map(String),
  };
  const parsed = parseChildForm(form, levels.data.map((l) => l.code), subjects.data, new Date().getFullYear());
  if (!parsed.ok) return { errors: parsed.errors, values, seq: _prev.seq + 1 };
  const v = parsed.value;
  const fail = (msg: string): ChildFormState => ({ errors: { form: msg }, values, seq: _prev.seq + 1 });

  if (childId === null) {
    // One transaction: child, active enrolment and subjects are all saved or none are.
    const { data: newId, error } = await supabase.rpc("add_child", {
      p_name: v.name, p_birth_year: v.birthYear, p_profile: v.profileType,
      p_class_level: v.classLevel, p_session: CURRENT_SESSION, p_subject_ids: v.subjectIds,
    });
    if (error) return fail("Could not add the child. Nothing was saved; please try again.");
    // Straight on to adding their device.
    redirect(typeof newId === "string" && UUID_RE.test(newId) ? `/children/${newId}?added=1` : "/");
  }

  if (!UUID_RE.test(childId)) return fail("Could not save the changes. Please try again.");
  // One transaction: child, active enrolment's class and the subject diff are all saved or none are.
  const { error } = await supabase.rpc("update_child", {
    p_child_id: childId, p_name: v.name, p_birth_year: v.birthYear, p_profile: v.profileType,
    p_class_level: v.classLevel, p_session: CURRENT_SESSION, p_subject_ids: v.subjectIds,
  });
  if (error) return fail("Could not save the changes. Nothing was changed; please try again.");
  redirect("/children");
}
