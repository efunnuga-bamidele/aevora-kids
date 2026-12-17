import { Suspense } from "react";
import Link from "next/link";
import { requestTime, requireParent } from "@/lib/dal";
import { relativeTime } from "@/lib/devices";
import { PAGE_SIZE, historyHref, mediaLabel, parseBefore, textPreview } from "@/lib/history";

export default function MessagesPage({ searchParams }: PageProps<"/messages">) {
  return (
    <>
      <h1>Messages</h1>
      <Suspense fallback={<p className="muted">Loading messages…</p>}><Messages searchParams={searchParams} /></Suspense>
    </>
  );
}

const one = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);

async function Messages({ searchParams }: { searchParams: PageProps<"/messages">["searchParams"] }) {
  const sp = await searchParams;
  const before = parseBefore(sp.before);
  const { supabase } = await requireParent();
  // RLS limits both queries to this parent's family.
  const children = await supabase.from("child").select("id, name").order("created_at");
  if (children.error) throw new Error(children.error.message);
  const childId = children.data.find((c) => c.id === one(sp.child))?.id ?? null;
  const childName = new Map(children.data.map((c) => [c.id, c.name]));

  let query = supabase.from("message").select("id, child_id, sender, approved, body, media_kind, received_at")
    .order("received_at", { ascending: false }).limit(PAGE_SIZE);
  if (childId) query = query.eq("child_id", childId);
  if (before) query = query.lt("received_at", before);
  const messages = await query;
  if (messages.error) throw new Error(messages.error.message);
  const now = requestTime();
  const older = messages.data.length === PAGE_SIZE ? messages.data[messages.data.length - 1].received_at : null;

  return (
    <>
      <p className="muted">WhatsApp messages your children&apos;s phones received, newest first.</p>
      {children.data.length > 1 && (
        <div className="chips">
          <Link href="/messages" aria-current={!childId}>Everyone</Link>
          {children.data.map((c) => <Link key={c.id} href={historyHref("/messages", c.id, null)} aria-current={c.id === childId}>{c.name}</Link>)}
        </div>
      )}

      {messages.data.length === 0 ? (
        <div className="card">
          <p className="muted">
            {before ? "No older messages."
              : "No messages yet. Messages appear here once your child's phone is linked and receives WhatsApp messages."}
          </p>
        </div>
      ) : messages.data.map((m) => {
        const media = mediaLabel(m.media_kind);
        const preview = m.body ? textPreview(m.body) : null;
        return (
          <section key={m.id} className="card">
            <div className="request-head">
              <div className="card-title">
                <strong>{m.sender}</strong>{!m.approved && <> <span className="badge">Not on the approved list</span></>}
                <span className="muted" style={{ display: "block" }}>To {childName.get(m.child_id) ?? "your child"}</span>
              </div>
              <span className="time">{relativeTime(m.received_at, now)}</span>
            </div>
            {media && <p><span className="badge muted">{media}</span></p>}
            {m.body && (preview ? (
              <div className="request-detail msg-more">
                <p className="msg-preview" style={{ whiteSpace: "pre-wrap" }}>{preview}</p>
                <details>
                  <summary><span className="more-label">Show the whole message</span><span className="less-label">Show less</span></summary>
                  <p style={{ whiteSpace: "pre-wrap" }}>{m.body}</p>
                </details>
              </div>
            ) : <p className="request-detail" style={{ whiteSpace: "pre-wrap" }}>{m.body}</p>)}
            {!m.body && !media && <p className="muted">No text.</p>}
          </section>
        );
      })}
      {(older || before) && (
        <p className="btns">
          {older && <Link className="btn secondary small" href={historyHref("/messages", childId, older)}>Show older</Link>}
          {before && <Link className="btn secondary small" href={historyHref("/messages", childId, null)}>Back to newest</Link>}
        </p>
      )}
    </>
  );
}
