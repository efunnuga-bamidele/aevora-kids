import { Suspense } from "react";
import { ProtectionNote } from "@/components/ProtectionNote";
import Link from "next/link";
import { requestTime, requireParent } from "@/lib/dal";
import { PLATFORM_LABELS, deviceHealth, relativeTime, releasedIds } from "@/lib/devices";
import { Notice } from "@/components/Notice";
import { AddDevice, DeletePendingButton, NewCodeButton } from "@/components/DeviceEnrol";
import { ChevronIcon, DeviceIcon, PlusIcon } from "@/components/icons";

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
  const [children, devices, releases] = await Promise.all([
    supabase.from("child").select("id, name").order("created_at"),
    supabase.from("device").select("id, child_id, platform, model, owner_status, last_seen, battery, protected").order("created_at"),
    supabase.from("command").select("device_id").eq("kind", "release").eq("status", "done"),
  ]);
  if (children.error) throw new Error(children.error.message);
  if (devices.error) throw new Error(devices.error.message);
  const released = releasedIds(releases.data);
  const now = requestTime();

  if (children.data.length === 0) {
    return (
      <div className="card empty">
        <p><strong>Add a child first</strong></p>
        <p className="muted">Then you can add their devices.</p>
        <Link className="btn" href="/children/new"><PlusIcon size={18} /> Add child</Link>
      </div>
    );
  }
  return (
    <>
      <Notice code={sp.notice} />
      {children.data.map((c) => {
        const mine = devices.data.filter((d) => d.child_id === c.id);
        return (
          <section key={c.id} className="card child" aria-labelledby={`child-${c.id}`}>
            <div className="child-head">
              <span className="avatar" aria-hidden="true">{c.name.trim().charAt(0).toUpperCase()}</span>
              <div className="child-title"><h2 id={`child-${c.id}`}>{c.name}</h2></div>
            </div>
            {mine.length === 0 ? (
              <div className="child-empty">
                <p className="muted">No devices yet.</p>
                <AddDevice child={c} />
              </div>
            ) : (
              <>
                <ul className="list">
                  {mine.map((d) => {
                    const h = deviceHealth({ ...d, released: released.has(d.id) }, now);
                    return (
                      <li key={d.id} className={d.owner_status === "retired" ? "retired" : undefined}>
                        <Link href={`/devices/${d.id}`} className="list-link">
                          <span className="list-icon"><DeviceIcon size={20} /></span>
                          <span className="list-main">
                            <strong>{PLATFORM_LABELS[d.platform] ?? d.platform}{d.model ? ` · ${d.model}` : ""}</strong>
                            <span className="muted">
                              Last seen {relativeTime(d.last_seen, now)}{d.battery !== null ? ` · battery ${d.battery}%` : ""}
                            </span>
                          </span>
                          <span className={`status ${h.tone}`}>{h.label}</span>
                          <ChevronIcon size={20} />
                        </Link>
                        {d.owner_status === "pending" && (
                          <div className="list-sub">
                            <ProtectionNote device={d} />
                            <NewCodeButton deviceId={d.id} />
                            <DeletePendingButton deviceId={d.id} />
                          </div>
                        )}
                      </li>
                    );
                  })}
                </ul>
                <div className="card-foot"><AddDevice child={c} /></div>
              </>
            )}
          </section>
        );
      })}
    </>
  );
}
