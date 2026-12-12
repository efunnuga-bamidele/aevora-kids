import { Suspense } from "react";
import { notFound } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { loadClassesAndSubjects } from "@/lib/queries";
import { CURRENT_SESSION } from "@/lib/child-form";
import { ChildForm } from "@/components/ChildForm";
import { saveChild } from "../actions";

export default function EditChildPage({ params }: PageProps<"/children/[id]">) {
  return (
    <>
      <h1>Edit child</h1>
      <Suspense fallback={<p className="muted">Loading…</p>}><EditChild params={params} /></Suspense>
    </>
  );
}

async function EditChild({ params }: { params: PageProps<"/children/[id]">["params"] }) {
  const { id } = await params;
  if (!/^[0-9a-f-]{36}$/i.test(id)) notFound();
  const { supabase } = await requireParent();
  const { data: child } = await supabase.from("child").select("id, name, birth_year, profile_type, current_class_level").eq("id", id).maybeSingle();
  if (!child) notFound();
  const { data: enr } = await supabase.from("enrolment").select("id").eq("child_id", id).eq("session", CURRENT_SESSION).maybeSingle();
  const chosen = enr ? (await supabase.from("child_subject").select("subject_id").eq("enrolment_id", enr.id)).data ?? [] : [];
  const { classLevels, subjects } = await loadClassesAndSubjects(supabase);
  return (
    <ChildForm action={saveChild.bind(null, child.id)} classLevels={classLevels} subjects={subjects} submitLabel="Save changes"
      initial={{ name: child.name, birth_year: child.birth_year ? String(child.birth_year) : "", profile_type: child.profile_type,
        class_level: child.current_class_level, subjectIds: chosen.map((c) => c.subject_id) }} />
  );
}
