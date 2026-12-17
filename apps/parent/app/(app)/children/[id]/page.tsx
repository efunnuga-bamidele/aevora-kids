import { Suspense } from "react";
import Link from "next/link";
import { notFound } from "next/navigation";
import { requestTime, requireParent } from "@/lib/dal";
import { loadClassesAndSubjects } from "@/lib/queries";
import { CURRENT_SESSION, UUID_RE } from "@/lib/child-form";
import { PLATFORM_LABELS, deviceHealth, releasedIds } from "@/lib/devices";
import { ChevronIcon, DeviceIcon } from "@/components/icons";
import { AddDevice, DeletePendingButton, NewCodeButton } from "@/components/DeviceEnrol";
import { Notice } from "@/components/Notice";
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
  const { data: child, error } = await supabase.from("child").select("id, name, birth_year, profile_type, current_class_level").eq("id", id).maybeSingle();
  if (error) throw new Error(error.message);  // a failed lookup is an error, not a missing child
  if (!child) notFound();
  const { data: enr } = await supabase.from("enrolment").select("id").eq("child_id", id).eq("session", CURRENT_SESSION).maybeSingle();
  const chosen = enr ? (await supabase.from("child_subject").select("subject_id").eq("enrolment_id", enr.id)).data ?? [] : [];
  const { classLevels, subjects } = await loadClassesAndSubjects(supabase);
  const [devices, releases] = await Promise.all([
    supabase.from("device").select("id, platform, model, owner_status, last_seen").eq("child_id", id).order("created_at"),
    supabase.from("command").select("device_id").eq("kind", "release").eq("status", "done"),
  ]);
  if (devices.error) throw new Error(devices.error.message);
  const released = releasedIds(releases.data);
  const now = requestTime();
  return (
    <>
      <Notice code={sp.notice} />
      {sp.added === "1" && <p className="notice" role="status">Added {child.name}. Now add their phone or laptop.</p>}
      <section className="card" aria-labelledby="child-devices">
        <h2 id="child-devices">{child.name}&apos;s devices</h2>
        <AddDevice child={{ id: child.id, name: child.name }} />
        {devices.data.length === 0 ? <p className="muted">No devices yet.</p> : (
          <ul className="list flush-in">
            {devices.data.map((d) => {
              const h = deviceHealth({ owner_status: d.owner_status, last_seen: d.last_seen, released: released.has(d.id) }, now);
              return (
                <li key={d.id}>
                  <Link href={`/devices/${d.id}`} className="list-link">
                    <span className="list-icon"><DeviceIcon size={20} /></span>
                    <span className="list-main">
                      <strong>{PLATFORM_LABELS[d.platform] ?? d.platform}</strong>
                      {d.model && <span className="muted">{d.model}</span>}
                    </span>
                    <span className={`status ${h.tone}`}>{h.label}</span>
                    <ChevronIcon size={20} />
                  </Link>
                  {d.owner_status === "pending" && (
                    <div className="list-sub">
                      <NewCodeButton deviceId={d.id} />
                      <DeletePendingButton deviceId={d.id} childId={child.id} />
                    </div>
                  )}
                </li>
              );
            })}
          </ul>
        )}
      </section>
      <ChildForm action={saveChild.bind(null, child.id)} classLevels={classLevels} subjects={subjects} submitLabel="Save changes"
      initial={{ name: child.name, birth_year: child.birth_year ? String(child.birth_year) : "", profile_type: child.profile_type,
        class_level: child.current_class_level, subjectIds: chosen.map((c) => c.subject_id) }} />
    </>
  );
}
