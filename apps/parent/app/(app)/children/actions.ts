"use server";
import { redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { CURRENT_SESSION, CURRICULUM_ID, parseChildForm } from "@/lib/child-form";
import type { ChildFormState } from "@/components/ChildForm";

/** Adds a child (childId null) or edits one. Also keeps the active 2026/2027 enrolment and its subjects in step. */
export async function saveChild(childId: string | null, _prev: ChildFormState, form: FormData): Promise<ChildFormState> {
  const { supabase, parent } = await requireParent();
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
  const childRow = { name: v.name, birth_year: v.birthYear, profile_type: v.profileType, current_class_level: v.classLevel };

  if (childId === null) {
    const { data: child, error } = await supabase.from("child")
      .insert({ ...childRow, family_id: parent.family_id, curriculum_id: CURRICULUM_ID }).select("id").single();
    if (error) return fail("Could not add the child. Please try again.");
    const { data: enr, error: e2 } = await supabase.from("enrolment")
      .insert({ child_id: child.id, class_level: v.classLevel, session: CURRENT_SESSION, status: "active" }).select("id").single();
    const e3 = enr && v.subjectIds.length
      ? (await supabase.from("child_subject").insert(v.subjectIds.map((subject_id) => ({ enrolment_id: enr.id, subject_id })))).error
      : null;
    if (e2 || e3) {
      // No multi-table transaction over the REST API: undo the child (enrolment and subjects cascade).
      await supabase.from("child").delete().eq("id", child.id);
      return fail("Could not set up the child's subjects. Nothing was saved; please try again.");
    }
    redirect("/");
  }

  const { data: updated, error } = await supabase.from("child").update(childRow).eq("id", childId).select("id");
  if (error || !updated?.length) return fail("Could not save the changes. Please try again.");

  const { data: existing } = await supabase.from("enrolment").select("id")
    .eq("child_id", childId).eq("session", CURRENT_SESSION).maybeSingle();
  let enrolmentId = existing?.id;
  if (enrolmentId) {
    const { error: e } = await supabase.from("enrolment").update({ class_level: v.classLevel }).eq("id", enrolmentId);
    if (e) return fail("Could not update the child's class for this session.");
  } else {
    const { data: enr, error: e } = await supabase.from("enrolment")
      .insert({ child_id: childId, class_level: v.classLevel, session: CURRENT_SESSION, status: "active" }).select("id").single();
    if (e) return fail("Could not enrol the child for this session.");
    enrolmentId = enr.id;
  }

  const { data: current, error: e4 } = await supabase.from("child_subject").select("subject_id").eq("enrolment_id", enrolmentId);
  if (e4) return fail("Could not load the child's subjects.");
  const have = new Set(current.map((r) => r.subject_id));
  const remove = [...have].filter((id) => !v.subjectIds.includes(id));
  const add = v.subjectIds.filter((id) => !have.has(id));
  if (remove.length) {
    const { error: e } = await supabase.from("child_subject").delete().eq("enrolment_id", enrolmentId).in("subject_id", remove);
    if (e) return fail("Could not update the child's subjects.");
  }
  if (add.length) {
    const { error: e } = await supabase.from("child_subject").insert(add.map((subject_id) => ({ enrolment_id: enrolmentId, subject_id })));
    if (e) return fail("Could not update the child's subjects.");
  }
  redirect("/");
}
