import { Suspense } from "react";
import { ProtectionNote } from "@/components/ProtectionNote";
import Link from "next/link";
import { notFound } from "next/navigation";
import { requestTime, requireParent } from "@/lib/dal";
import { PLATFORM_LABELS, STATUS_LABELS, UUID_RE, describeCommand, relativeTime } from "@/lib/devices";
import { NewCodeButton } from "@/components/DeviceEnrol";
import { CommandPanel, OfflineCode, OwnerActions, SmsPanel } from "@/components/DeviceControls";

const COMMAND_STATUS: Record<string, string> = { queued: "Waiting", delivered: "Delivered", done: "Done", failed: "Failed" };

export default function DevicePage({ params }: PageProps<"/devices/[id]">) {
  return (
    <>
      <p><Link href="/devices">← Devices</Link></p>
      <Suspense fallback={<p className="muted">Loading device…</p>}><Device params={params} /></Suspense>
    </>
  );
}

async function Device({ params }: { params: PageProps<"/devices/[id]">["params"] }) {
  const { id } = await params;
  if (!UUID_RE.test(id)) notFound();
  const { supabase } = await requireParent();
  const { data: d } = await supabase.from("device").select("id, child_id, platform, model, owner_status, last_seen, battery, protected").eq("id", id).maybeSingle();
  if (!d) notFound();
  const [{ data: child }, commands] = await Promise.all([
    supabase.from("child").select("name").eq("id", d.child_id).maybeSingle(),
    supabase.from("command").select("id, kind, payload, status, created_at, done_at").eq("device_id", id).order("created_at", { ascending: false }).limit(30),
  ]);
  if (commands.error) throw new Error(commands.error.message);
  const now = requestTime();
  const name = `${child?.name ?? "the child"}'s ${(PLATFORM_LABELS[d.platform] ?? d.platform).toLowerCase()}`;
  const controllable = d.owner_status === "active" || d.owner_status === "lost";

  return (
    <>
      <h1>{name}</h1>
      <div className="card">
        <p><span className="badge">{STATUS_LABELS[d.owner_status] ?? d.owner_status}</span>{d.model ? ` ${d.model}` : ""}</p>
        <p className="muted">Last seen {relativeTime(d.last_seen, now)}{d.battery !== null ? ` · battery ${d.battery}%` : ""}</p>
        <ProtectionNote device={d} />
        {d.owner_status === "pending" && <><p>This device has not been set up yet.</p><NewCodeButton deviceId={d.id} /></>}
      </div>
      {controllable && (
        <>
          <CommandPanel deviceId={d.id} deviceName={name} />
          <SmsPanel deviceId={d.id} />
          <OfflineCode deviceId={d.id} />
        </>
      )}
      <h2>Command history</h2>
      {commands.data.length === 0 ? <p className="muted">No commands sent yet.</p> : (
        <div className="card">
          <ul className="history">
            {commands.data.map((c) => (
              <li key={c.id} className="row">
                <span>{describeCommand(c.kind, (c.payload ?? {}) as Record<string, unknown>)}<br /><span className="muted">{relativeTime(c.created_at, now)}</span></span>
                <span className="badge">{COMMAND_STATUS[c.status] ?? c.status}</span>
              </li>
            ))}
          </ul>
        </div>
      )}
      <OwnerActions deviceId={d.id} status={d.owner_status} />
    </>
  );
}
