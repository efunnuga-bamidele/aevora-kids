import { Suspense } from "react";
import Link from "next/link";
import { requireParent } from "@/lib/dal";
import { CURRENT_SESSION } from "@/lib/child-form";

export default function ChildrenPage() {
  return (
    <Suspense fallback={<p className="muted">Loading your children…</p>}>
      <Children />
    </Suspense>
  );
}

async function Children() {
  const { supabase, parent } = await requireParent();
  const [children, levels, enrolments] = await Promise.all([
    supabase.from("child").select("id, name, birth_year, profile_type, current_class_level").order("created_at"),
    supabase.from("class_level").select("code, name"),
    supabase.from("enrolment").select("id, child_id").eq("session", CURRENT_SESSION).eq("status", "active"),
  ]);
  if (children.error) throw new Error(children.error.message);
  const levelName = new Map((levels.data ?? []).map((l) => [l.code, l.name]));
  const enrolmentIds = (enrolments.data ?? []).map((e) => e.id);
  const subjects = enrolmentIds.length
    ? (await supabase.from("child_subject").select("enrolment_id").in("enrolment_id", enrolmentIds)).data ?? []
    : [];
  const subjectCount = (childId: string) => {
    const e = enrolments.data?.find((x) => x.child_id === childId);
    return e ? subjects.filter((s) => s.enrolment_id === e.id).length : 0;
  };

  return (
    <>
      <div className="row">
        <h1>Hello, {parent.name}</h1>
        <Link className="btn" href="/children/new">Add child</Link>
      </div>
      {children.data.length === 0 && <div className="card"><p>No children yet. Tap <strong>Add child</strong> to start.</p></div>}
      {children.data.map((c) => (
        <div key={c.id} className="card row">
          <div>
            <strong>{c.name}</strong>
            <div className="muted">
              {levelName.get(c.current_class_level) ?? c.current_class_level} · {c.profile_type === "early" ? "Early" : "Senior"}
              {c.birth_year ? ` · born ${c.birth_year}` : ""} · {subjectCount(c.id)} subjects
            </div>
          </div>
          <Link href={`/children/${c.id}`}>Edit</Link>
        </div>
      ))}
    </>
  );
}
