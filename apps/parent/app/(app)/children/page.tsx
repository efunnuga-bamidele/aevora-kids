import { Suspense } from "react";
import Link from "next/link";
import { requireParent } from "@/lib/dal";
import { CURRENT_SESSION } from "@/lib/child-form";
import { ChevronIcon, PlusIcon } from "@/components/icons";

export default function ChildrenPage() {
  return (
    <>
      <div className="page-head">
        <h1>Children</h1>
        <Link className="btn small" href="/children/new"><PlusIcon size={18} /> Add child</Link>
      </div>
      <Suspense fallback={<p className="muted">Loading your children…</p>}>
        <Children />
      </Suspense>
    </>
  );
}

async function Children() {
  const { supabase } = await requireParent();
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

  if (children.data.length === 0) {
    return (
      <div className="card empty">
        <p><strong>No children yet</strong></p>
        <p className="muted">Add each child with their class, so Novrin can set up their subjects.</p>
        <Link className="btn" href="/children/new">Add child</Link>
      </div>
    );
  }
  return (
    <ul className="list card flush">
      {children.data.map((c) => (
        <li key={c.id}>
          <Link href={`/children/${c.id}`} className="list-link">
            <span className="avatar" aria-hidden="true">{c.name.trim().charAt(0).toUpperCase()}</span>
            <span className="list-main">
              <strong>{c.name}</strong>
              <span className="muted">
                {levelName.get(c.current_class_level) ?? c.current_class_level} · {c.profile_type === "early" ? "Early" : "Senior"}
                {c.birth_year ? ` · born ${c.birth_year}` : ""} · {subjectCount(c.id)} subjects
              </span>
            </span>
            <span className="list-action">Edit</span>
            <ChevronIcon size={20} />
          </Link>
        </li>
      ))}
    </ul>
  );
}
