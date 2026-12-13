import { Suspense } from "react";
import Link from "next/link";
import { notFound } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { loadClassesAndSubjects } from "@/lib/queries";
import { CURRENT_SESSION, UUID_RE } from "@/lib/child-form";
import { PLATFORM_LABELS, STATUS_LABELS } from "@/lib/devices";
import { AddDevice } from "@/components/DeviceEnrol";
import { ChildForm } from "@/components/ChildForm";
import { saveChild } from "../actions";

export default function EditChildPage({ params, searchParams }: PageProps<"/children/[id]">) {
  return (
    <>
      <h1>Edit child</h1>
      <Suspense fallback={<p className="muted">Loading…</p>}><EditChild params={params} searchParams={searchParams} /></Suspense>
    </>
  );
}

async function EditChild({ params, searchParams }: { params: PageProps<"/children/[id]">["params"]; searchParams: PageProps<"/children/[id]">["searchParams"] }) {
  const [{ id }, sp] = await Promise.all([params, searchParams]);
  if (!UUID_RE.test(id)) notFound();
  const { supabase } = await requireParent();
  const { data: child } = await supabase.from("child").select("id, name, birth_year, profile_type, current_class_level").eq("id", id).maybeSingle();
  if (!child) notFound();
  const { data: enr } = await supabase.from("enrolment").select("id").eq("child_id", id).eq("session", CURRENT_SESSION).maybeSingle();
  const chosen = enr ? (await supabase.from("child_subject").select("subject_id").eq("enrolment_id", enr.id)).data ?? [] : [];
  const { classLevels, subjects } = await loadClassesAndSubjects(supabase);
  const devices = await supabase.from("device").select("id, platform, model, owner_status").eq("child_id", id).order("created_at");
  if (devices.error) throw new Error(devices.error.message);
  return (
    <>
      {sp.added === "1" && <p className="notice" role="status">Added {child.name}. Now add their phone or laptop.</p>}
      <div className="card">
        <h2>{child.name}&apos;s devices</h2>
        {devices.data.length === 0 && <p className="muted">No devices yet.</p>}
        {devices.data.map((d) => (
          <p key={d.id}>
            <Link href={`/devices/${d.id}`}><strong>{PLATFORM_LABELS[d.platform] ?? d.platform}</strong></Link>
            {d.model ? ` · ${d.model}` : ""} <span className="badge">{STATUS_LABELS[d.owner_status] ?? d.owner_status}</span>
          </p>
        ))}
        <AddDevice child={{ id: child.id, name: child.name }} />
      </div>
      <ChildForm action={saveChild.bind(null, child.id)} classLevels={classLevels} subjects={subjects} submitLabel="Save changes"
      initial={{ name: child.name, birth_year: child.birth_year ? String(child.birth_year) : "", profile_type: child.profile_type,
        class_level: child.current_class_level, subjectIds: chosen.map((c) => c.subject_id) }} />
    </>
  );
}
