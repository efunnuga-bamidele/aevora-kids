import { Suspense } from "react";
import { requireParent } from "@/lib/dal";
import { describeDetail, kindLabel, timeAgo } from "@/lib/requests";
import { SubmitButton } from "@/components/ActionForm";
import { Notice } from "@/components/Notice";
import { decideRequest } from "./actions";

export default function RequestsPage({ searchParams }: PageProps<"/requests">) {
  return (
    <>
      <h1>Requests</h1>
      <Suspense fallback={<p className="muted">Loading requests…</p>}><Requests searchParams={searchParams} /></Suspense>
    </>
  );
}

async function Requests({ searchParams }: { searchParams: PageProps<"/requests">["searchParams"] }) {
  const sp = await searchParams;
  const { supabase } = await requireParent();
  const [children, pending, decided] = await Promise.all([
    supabase.from("child").select("id, name"),
    supabase.from("request").select("id, child_id, kind, detail, created_at").eq("status", "pending").order("created_at"),
    supabase.from("request").select("id, child_id, kind, detail, status, created_at, decided_at")
      .neq("status", "pending").order("decided_at", { ascending: false }).limit(20),
  ]);
  if (children.error) throw new Error(children.error.message);
  if (pending.error) throw new Error(pending.error.message);
  if (decided.error) throw new Error(decided.error.message);
  const name = new Map(children.data.map((c) => [c.id, c.name]));
  const now = new Date();

  return (
    <>
      <Notice code={sp.notice} />
      <div className="section-head"><h2>Waiting for you</h2></div>
      {pending.data.length === 0 && <div className="card"><p className="muted">No requests waiting.</p></div>}
      {pending.data.map((r) => {
        const child = name.get(r.child_id) ?? "Child";
        const detail = describeDetail(r.kind, r.detail);
        return (
          <section key={r.id} className="card">
            <div className="request-head">
              <span className="avatar" aria-hidden="true">{child.trim().charAt(0).toUpperCase()}</span>
              <div className="card-title">
                <strong>{child}: {kindLabel(r.kind)}</strong>
              </div>
              <span className="time">{timeAgo(r.created_at, now)}</span>
            </div>
            {detail && <p className="request-detail">{detail}</p>}
            <form action={decideRequest} className="split">
              <input type="hidden" name="id" value={r.id} />
              <SubmitButton name="decision" value="approve" label="Approve" />
              <SubmitButton name="decision" value="deny" label="Deny" className="btn secondary" />
            </form>
          </section>
        );
      })}

      <div className="section-head"><h2>Recently decided</h2></div>
      {decided.data.length === 0 ? <p className="muted">Nothing decided yet.</p> : (
        <ul className="list card flush">
          {decided.data.map((r) => {
            const detail = describeDetail(r.kind, r.detail);
            return (
              <li key={r.id} className="list-row">
                <span className="list-main">
                  <span>{name.get(r.child_id) ?? "Child"}: {kindLabel(r.kind)}</span>
                  <span className="muted">
                    {detail}{detail ? " · " : ""}asked {timeAgo(r.created_at, now)}
                    {r.decided_at ? `, decided ${timeAgo(r.decided_at, now)}` : ""}
                  </span>
                </span>
                <span className={r.status === "approved" ? "status ok" : "status muted"}>{r.status === "approved" ? "Approved" : "Denied"}</span>
              </li>
            );
          })}
        </ul>
      )}
    </>
  );
}
