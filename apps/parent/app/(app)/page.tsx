import { Suspense } from "react";
import Link from "next/link";
import { requestTime, requireParent } from "@/lib/dal";
import { PLATFORM_LABELS, deviceHealth, relativeTime, releasedIds } from "@/lib/devices";
import { kindLabel } from "@/lib/requests";
import { ChevronIcon, DeviceIcon, InboxIcon, PlusIcon } from "@/components/icons";

export default function HomePage() {
  return (
    <Suspense fallback={<><h1>Home</h1><p className="muted">Loading your family…</p></>}>
      <Home />
    </Suspense>
  );
}

async function Home() {
  const { supabase, parent } = await requireParent();
  const [children, levels, allDevices, pending, releases] = await Promise.all([
    supabase.from("child").select("id, name, profile_type, current_class_level").order("created_at"),
    supabase.from("class_level").select("code, name"),
    supabase.from("device").select("id, child_id, platform, model, owner_status, last_seen, battery").neq("owner_status", "retired").order("created_at"),
    supabase.from("request").select("id, child_id, kind").eq("status", "pending").order("created_at"),
    supabase.from("command").select("device_id").eq("kind", "release").eq("status", "done"),
  ]);
  if (children.error) throw new Error(children.error.message);
  if (allDevices.error) throw new Error(allDevices.error.message);
  // Like retired ones, phones Novrin was removed from are left off the home page (they show as Removed under Devices).
  const released = releasedIds(releases.data);
  const devices = { data: allDevices.data.filter((d) => !released.has(d.id)) };
  if (pending.error) throw new Error(pending.error.message);
  const levelName = new Map((levels.data ?? []).map((l) => [l.code, l.name]));
  const now = requestTime();
  const firstName = parent.name.trim().split(/\s+/)[0];

  if (children.data.length === 0) {
    return (
      <>
        <h1>Welcome, {firstName}</h1>
        <div className="card empty">
          <p><strong>Start by adding your children</strong></p>
          <p className="muted">Add each child with their class. Then you can set up their phone or laptop and see them here at a glance.</p>
          <Link className="btn" href="/children/new"><PlusIcon size={18} /> Add your first child</Link>
        </div>
      </>
    );
  }

  const needsAttention = devices.data.filter((d) => deviceHealth(d, now).tone !== "ok").length;
  return (
    <>
      <h1>Hello, {firstName}</h1>
      <div className="stats">
        <Link href="/requests" className={pending.data.length ? "stat warn" : "stat"}>
          <span className="stat-num">{pending.data.length}</span>
          <span className="stat-label">{pending.data.length === 1 ? "request waiting" : "requests waiting"}</span>
        </Link>
        <Link href="/devices" className={needsAttention ? "stat warn" : "stat"}>
          <span className="stat-num">{devices.data.length - needsAttention}<span className="stat-of">/{devices.data.length}</span></span>
          <span className="stat-label">devices active</span>
        </Link>
      </div>

      {children.data.map((c) => {
        const mine = devices.data.filter((d) => d.child_id === c.id);
        const asks = pending.data.filter((r) => r.child_id === c.id);
        return (
          <section key={c.id} className="card child" aria-labelledby={`child-${c.id}`}>
            <div className="child-head">
              <span className="avatar" aria-hidden="true">{c.name.trim().charAt(0).toUpperCase()}</span>
              <div className="child-title">
                <h2 id={`child-${c.id}`}>{c.name}</h2>
                <span className="muted">{levelName.get(c.current_class_level) ?? c.current_class_level} · {c.profile_type === "early" ? "Early" : "Senior"}</span>
              </div>
              <Link href={`/children/${c.id}`} className="btn secondary small">Details</Link>
            </div>

            {asks.length > 0 && (
              <Link href="/requests" className="callout warn">
                <InboxIcon size={20} />
                <span><strong>{asks.length === 1 ? "1 request waiting" : `${asks.length} requests waiting`}</strong>
                  <span className="callout-sub">{[...new Set(asks.map((r) => kindLabel(r.kind)))].join(", ")}</span></span>
                <ChevronIcon size={20} />
              </Link>
            )}

            {mine.length === 0 ? (
              <div className="child-empty">
                <p className="muted">No device set up yet.</p>
                <Link href={`/children/${c.id}#child-devices`} className="btn small"><PlusIcon size={18} /> Add a device</Link>
              </div>
            ) : (
              <ul className="list">
                {mine.map((d) => {
                  const h = deviceHealth(d, now);
                  return (
                    <li key={d.id}>
                      <Link href={`/devices/${d.id}`} className="list-link">
                        <span className="list-icon"><DeviceIcon size={20} /></span>
                        <span className="list-main">
                          <strong>{PLATFORM_LABELS[d.platform] ?? d.platform}{d.model ? ` · ${d.model}` : ""}</strong>
                          <span className="muted">
                            {d.owner_status === "pending" ? "Needs its set-up code" : d.last_seen ? `Seen ${relativeTime(d.last_seen, now)}` : "Not seen yet"}
                            {d.battery !== null ? ` · battery ${d.battery}%` : ""}
                          </span>
                        </span>
                        <span className={`status ${h.tone}`}>{h.label}</span>
                        <ChevronIcon size={20} />
                      </Link>
                    </li>
                  );
                })}
              </ul>
            )}
          </section>
        );
      })}
    </>
  );
}
