import { Suspense } from "react";
import Link from "next/link";
import { requestTime, requireParent } from "@/lib/dal";
import { PLATFORM_LABELS, relativeTime } from "@/lib/devices";
import { PAGE_SIZE, commandSentence, commandStatus, historyHref, parseBefore, smsStatus } from "@/lib/history";

export default function CommandsPage({ searchParams }: PageProps<"/commands">) {
  return (
    <>
      <h1>Commands</h1>
      <Suspense fallback={<p className="muted">Loading commands…</p>}><Commands searchParams={searchParams} /></Suspense>
    </>
  );
}

const one = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);

async function Commands({ searchParams }: { searchParams: PageProps<"/commands">["searchParams"] }) {
  const sp = await searchParams;
  const before = parseBefore(sp.before);
  const { supabase } = await requireParent();
  // RLS limits every query to this parent's family.
  const [children, devices] = await Promise.all([
    supabase.from("child").select("id, name").order("created_at"),
    supabase.from("device").select("id, child_id, platform"),
  ]);
  if (children.error) throw new Error(children.error.message);
  if (devices.error) throw new Error(devices.error.message);
  const childId = children.data.find((c) => c.id === one(sp.child))?.id ?? null;
  const childName = new Map(children.data.map((c) => [c.id, c.name]));
  const device = new Map(devices.data.map((d) => [d.id, d]));
  const ids = devices.data.filter((d) => !childId || d.child_id === childId).map((d) => d.id);

  let commandQuery = supabase.from("command").select("id, device_id, kind, payload, status, created_at")
    .in("device_id", ids).order("created_at", { ascending: false }).limit(PAGE_SIZE);
  if (before) commandQuery = commandQuery.lt("created_at", before);
  const [commands, sms] = ids.length === 0
    ? [{ data: [], error: null }, { data: [], error: null }]
    : await Promise.all([
      commandQuery,
      before ? Promise.resolve({ data: [], error: null }) // text messages show on the first page only
        : supabase.from("sms_command").select("id, device_id, from_number, command, code_ok, result, received_at")
          .in("device_id", ids).order("received_at", { ascending: false }).limit(20),
    ]);
  if (commands.error) throw new Error(commands.error.message);
  if (sms.error) throw new Error(sms.error.message);
  const now = requestTime();
  const whose = (deviceId: string) => {
    const d = device.get(deviceId);
    const kind = d ? PLATFORM_LABELS[d.platform] ?? "Device" : "Device";
    return `${(d && childName.get(d.child_id)) ?? "Child"} · ${kind}`;
  };
  const older = commands.data.length === PAGE_SIZE ? commands.data[commands.data.length - 1].created_at : null;

  return (
    <>
      <div className="card">
        <p>Everything sent to your children&apos;s phones and laptops, newest first.</p>
        <p className="muted">To lock a device, give bonus minutes or change its data, open it from <Link href="/devices">Devices</Link>.</p>
      </div>
      {children.data.length > 1 && (
        <div className="chips">
          <Link href="/commands" aria-current={!childId}>Everyone</Link>
          {children.data.map((c) => <Link key={c.id} href={historyHref("/commands", c.id, null)} aria-current={c.id === childId}>{c.name}</Link>)}
        </div>
      )}

      <div className="section-head"><h2>Sent from this website or the app</h2></div>
      {commands.data.length === 0 ? (
        <div className="card"><p className="muted">{before ? "No older commands." : "No commands sent yet."}</p></div>
      ) : (
        <ul className="list card flush">
          {commands.data.map((c) => {
            const d = device.get(c.device_id);
            const s = commandStatus(c.status, c.payload, now);
            return (
              <li key={c.id} className="list-row">
                <span className="list-main">
                  <span>{commandSentence(c.kind, c.payload, d?.platform)}</span>
                  <span className="muted">{whose(c.device_id)} · {relativeTime(c.created_at, now)}</span>
                </span>
                <span className={`status ${s.tone}`}>{s.label}</span>
              </li>
            );
          })}
        </ul>
      )}
      {(older || before) && (
        <p className="btns">
          {older && <Link className="btn secondary small" href={historyHref("/commands", childId, older)}>Show older</Link>}
          {before && <Link className="btn secondary small" href={historyHref("/commands", childId, null)}>Back to newest</Link>}
        </p>
      )}

      {sms.data.length > 0 && <>
        <div className="section-head">
          <h2>Sent by text message</h2>
          <p className="muted">Text-message commands a phone received, for when it had no internet.</p>
        </div>
        <ul className="list card flush">
          {sms.data.map((m) => {
            const s = smsStatus(m.code_ok);
            return (
              <li key={m.id} className="list-row">
                <span className="list-main">
                  <span>&ldquo;{m.command}&rdquo; from {m.from_number}</span>
                  <span className="muted">
                    {whose(m.device_id)} · {relativeTime(m.received_at, now)}{m.result ? ` · ${m.result}` : ""}
                  </span>
                </span>
                <span className={`status ${s.tone}`}>{s.label}</span>
              </li>
            );
          })}
        </ul>
      </>}
    </>
  );
}
