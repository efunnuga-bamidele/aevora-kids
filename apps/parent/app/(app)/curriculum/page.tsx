import { Suspense } from "react";
import Link from "next/link";
import { requireParent } from "@/lib/dal";
import { loadClassesAndSubjects } from "@/lib/queries";
import { buildTerm } from "@/lib/curriculum";

export default function CurriculumPage({ searchParams }: PageProps<"/curriculum">) {
  return (
    <>
      <h1>Curriculum</h1>
      <Suspense fallback={<p className="muted">Loading…</p>}><Browser searchParams={searchParams} /></Suspense>
    </>
  );
}

const one = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);
const href = (cls?: string, subject?: string, term?: number) => {
  const q = new URLSearchParams();
  if (cls) q.set("class", cls);
  if (subject) q.set("subject", subject);
  if (term) q.set("term", String(term));
  return `/curriculum?${q}`;
};

async function Browser({ searchParams }: { searchParams: PageProps<"/curriculum">["searchParams"] }) {
  const sp = await searchParams;
  const { supabase } = await requireParent();
  const { classLevels, subjects } = await loadClassesAndSubjects(supabase);

  const cls = classLevels.find((c) => c.code === one(sp.class))?.code;
  const classSubjects = cls ? subjects.filter((s) => s.class_level === cls) : [];
  const subject = classSubjects.find((s) => s.id === one(sp.subject));
  const termNo = [1, 2, 3].find((t) => String(t) === one(sp.term));

  return (
    <>
      <h2>Class</h2>
      <div className="chips">
        {classLevels.map((c) => <Link key={c.code} href={href(c.code)} aria-current={c.code === cls}>{c.name}</Link>)}
      </div>
      {cls && (
        <>
          <h2>Subject</h2>
          <div className="chips">
            {classSubjects.map((s) => <Link key={s.id} href={href(cls, s.id)} aria-current={s.id === subject?.id}>{s.name}</Link>)}
          </div>
        </>
      )}
      {subject && (
        <>
          <h2>Term</h2>
          <div className="chips">
            {[1, 2, 3].map((t) => <Link key={t} href={href(cls, subject.id, t)} aria-current={t === termNo}>Term {t}</Link>)}
          </div>
        </>
      )}
      {subject && termNo && <Term subjectId={subject.id} term={termNo} name={subject.name} />}
      {!subject && <p className="muted">Choose a class, then a subject and a term.</p>}
    </>
  );
}

async function Term({ subjectId, term, name }: { subjectId: string; term: number; name: string }) {
  const { supabase } = await requireParent();
  const [weeks, topics] = await Promise.all([
    supabase.from("curriculum_week").select("week, kind").eq("subject_id", subjectId).eq("term", term),
    supabase.from("topic").select("week, ord, title, subtopics, status").eq("subject_id", subjectId).eq("term", term),
  ]);
  if (weeks.error) throw new Error(weeks.error.message);
  if (topics.error) throw new Error(topics.error.message);

  return (
    <>
      <h2>{name}, Term {term}</h2>
      <ul className="list card flush">
        {buildTerm(weeks.data, topics.data).map((w) => (
          <li key={w.week} className="list-row">
            <span className="list-num" aria-hidden="true">{w.week}</span>
            <div className="list-main">
              <strong>Week {w.week} {w.label && <span className="week-kind">{w.label}</span>}</strong>
              {!w.label && w.topics.length === 0 && <span className="muted">No topics yet.</span>}
              {w.topics.map((t) => (
                <div key={t.ord}>
                  <div>{t.title} {t.status === "draft" && <span className="badge">Draft</span>}</div>
                  {t.subtopics.length > 0 && <ul className="subtopics">{t.subtopics.map((s) => <li key={s}>{s}</li>)}</ul>}
                </div>
              ))}
            </div>
          </li>
        ))}
      </ul>
    </>
  );
}
