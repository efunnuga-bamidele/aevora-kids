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
      <h2>Waiting for you</h2>
      {pending.data.length === 0 && <div className="card"><p className="muted">No requests waiting.</p></div>}
      {pending.data.map((r) => (
        <div key={r.id} className="card">
          <div className="row">
            <strong>{name.get(r.child_id) ?? "Child"}: {kindLabel(r.kind)}</strong>
            <span className="muted">{timeAgo(r.created_at, now)}</span>
          </div>
          {describeDetail(r.kind, r.detail) && <p>{describeDetail(r.kind, r.detail)}</p>}
          <form action={decideRequest} className="row">
            <input type="hidden" name="id" value={r.id} />
            <SubmitButton name="decision" value="approve" label="Approve" />
            <SubmitButton name="decision" value="deny" label="Deny" className="btn secondary" />
          </form>
        </div>
      ))}

      <h2>Recently decided</h2>
      {decided.data.length === 0 && <p className="muted">Nothing decided yet.</p>}
      {decided.data.map((r) => (
        <div key={r.id} className="card">
          <div className="row">
            <span>{name.get(r.child_id) ?? "Child"}: {kindLabel(r.kind)}</span>
            <span className={r.status === "approved" ? "badge ok" : "badge"}>{r.status === "approved" ? "Approved" : "Denied"}</span>
          </div>
          <div className="muted">
            {describeDetail(r.kind, r.detail)}{describeDetail(r.kind, r.detail) ? " · " : ""}asked {timeAgo(r.created_at, now)}
            {r.decided_at ? `, decided ${timeAgo(r.decided_at, now)}` : ""}
          </div>
        </div>
      ))}
    </>
  );
}
