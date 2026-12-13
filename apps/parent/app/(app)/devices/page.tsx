import { Suspense } from "react";
import { ProtectionNote } from "@/components/ProtectionNote";
import Link from "next/link";
import { requestTime, requireParent } from "@/lib/dal";
import { PLATFORM_LABELS, STATUS_LABELS, relativeTime } from "@/lib/devices";
import { Notice } from "@/components/Notice";
import { AddDevice, NewCodeButton } from "@/components/DeviceEnrol";

export default function DevicesPage({ searchParams }: PageProps<"/devices">) {
  return (
    <>
      <h1>Devices</h1>
      <Suspense fallback={<p className="muted">Loading devices…</p>}><Devices searchParams={searchParams} /></Suspense>
    </>
  );
}

async function Devices({ searchParams }: { searchParams: PageProps<"/devices">["searchParams"] }) {
  const sp = await searchParams;
  const { supabase } = await requireParent();
  const [children, devices] = await Promise.all([
    supabase.from("child").select("id, name").order("created_at"),
    supabase.from("device").select("id, child_id, platform, model, owner_status, last_seen, battery, protected").order("created_at"),
  ]);
  if (children.error) throw new Error(children.error.message);
  if (devices.error) throw new Error(devices.error.message);
  const now = requestTime();

  if (children.data.length === 0) return <div className="card"><p>Add a child first, then you can add their devices.</p><Link href="/children/new">Add child</Link></div>;
  return (
    <>
      <Notice code={sp.notice} />
      <AddDevice kids={children.data} />
      {children.data.map((c) => {
        const mine = devices.data.filter((d) => d.child_id === c.id);
        return (
          <section key={c.id}>
            <h2>{c.name}</h2>
            {mine.length === 0 && <p className="muted">No devices yet.</p>}
            <AddDevice child={c} />
            {mine.map((d) => (
              <div key={d.id} className={d.owner_status === "retired" ? "card retired" : "card"}>
                <div className="row">
                  <div>
                    <Link href={`/devices/${d.id}`}><strong>{PLATFORM_LABELS[d.platform] ?? d.platform}</strong></Link>
                    {d.model ? ` · ${d.model}` : ""} <span className="badge">{STATUS_LABELS[d.owner_status] ?? d.owner_status}</span>
                    <div className="muted">
                      Last seen {relativeTime(d.last_seen, now)}{d.battery !== null ? ` · battery ${d.battery}%` : ""}
                    </div>
                  </div>
                  <Link href={`/devices/${d.id}`}>Open</Link>
                </div>
                <ProtectionNote device={d} />
                {d.owner_status === "pending" && <NewCodeButton deviceId={d.id} />}
              </div>
            ))}
          </section>
        );
      })}
    </>
  );
}
