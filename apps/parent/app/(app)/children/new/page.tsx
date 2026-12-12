import { Suspense } from "react";
import { requireParent } from "@/lib/dal";
import { loadClassesAndSubjects } from "@/lib/queries";
import { ChildForm } from "@/components/ChildForm";
import { saveChild } from "../actions";

export default function NewChildPage() {
  return (
    <>
      <h1>Add a child</h1>
      <Suspense fallback={<p className="muted">Loading…</p>}><NewChild /></Suspense>
    </>
  );
}

async function NewChild() {
  const { supabase } = await requireParent();
  const { classLevels, subjects } = await loadClassesAndSubjects(supabase);
  return (
    <ChildForm action={saveChild.bind(null, null)} classLevels={classLevels} subjects={subjects} submitLabel="Add child"
      initial={{ name: "", birth_year: "", profile_type: "", class_level: "", subjectIds: [] }} />
  );
}
