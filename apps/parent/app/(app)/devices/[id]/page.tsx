import { Suspense } from "react";
import { ProtectionNote } from "@/components/ProtectionNote";
import Link from "next/link";
import { notFound } from "next/navigation";
import { requestTime, requireParent } from "@/lib/dal";
import { PLATFORM_LABELS, UUID_RE, describeCommand, deviceHealth, locationText, mapUrl, relativeTime } from "@/lib/devices";
import { DeletePendingButton, NewCodeButton } from "@/components/DeviceEnrol";
import { CommandPanel, LocateButton, OfflineCode, OwnerActions, SetupModePanel, SmsPanel } from "@/components/DeviceControls";
import { DeviceIcon } from "@/components/icons";
import { AutoRefresh } from "@/components/AutoRefresh";
import { isWaiting } from "@/lib/auto-refresh";

const COMMAND_STATUS: Record<string, { label: string; tone: string }> = {
  queued: { label: "Waiting", tone: "warn" }, delivered: { label: "Delivered", tone: "ok" },
  done: { label: "Done", tone: "ok" }, failed: { label: "Failed", tone: "danger" },
};

export default function DevicePage({ params }: PageProps<"/devices/[id]">) {
  return (
    <>
      <Link href="/devices" className="back">← Devices</Link>
      <Suspense fallback={<p className="muted">Loading device…</p>}><Device params={params} /></Suspense>
    </>
  );
}

async function Device({ params }: { params: PageProps<"/devices/[id]">["params"] }) {
  const { id } = await params;
  if (!UUID_RE.test(id)) notFound();
  const { supabase } = await requireParent();
  const { data: d, error } = await supabase.from("device").select("id, child_id, platform, model, owner_status, last_seen, battery, protected").eq("id", id).maybeSingle();
  if (error) throw new Error(error.message);  // a failed lookup is an error, not a missing device
  if (!d) notFound();
  const [{ data: child }, commands, release, location] = await Promise.all([
    supabase.from("child").select("name").eq("id", d.child_id).maybeSingle(),
    supabase.from("command").select("id, kind, payload, status, created_at, done_at").eq("device_id", id).order("created_at", { ascending: false }).limit(30),
    supabase.from("command").select("id").eq("device_id", id).eq("kind", "release").eq("status", "done").limit(1),
    supabase.from("device_location").select("lat, lng, accuracy_m, at").eq("device_id", id).maybeSingle(),
  ]);
  if (commands.error) throw new Error(commands.error.message);
  const now = requestTime();
  const name = `${child?.name ?? "the child"}'s ${(PLATFORM_LABELS[d.platform] ?? d.platform).toLowerCase()}`;
  // A done release command means Novrin let go of the phone: it no longer acts on commands.
  const released = (release.data?.length ?? 0) > 0;
  const controllable = !released && (d.owner_status === "active" || d.owner_status === "lost");
  const health = deviceHealth({ ...d, released }, now);

  return (
    <>
      <AutoRefresh waiting={commands.data.some((c) => isWaiting(c.status))} />
      <section className="card">
        <div className="card-head">
          <span className="list-icon"><DeviceIcon size={20} /></span>
          <div className="card-title">
            <h1>{name}</h1>
            {d.model && <span className="muted">{d.model}</span>}
          </div>
          <span className={`status ${health.tone}`}>{health.label}</span>
        </div>
        <dl className="facts">
          <dt>Last seen</dt><dd>{relativeTime(d.last_seen, now)}</dd>
          {d.battery !== null && <><dt>Battery</dt><dd>{d.battery}%</dd></>}
        </dl>
        <ProtectionNote device={{ ...d, released }} />
        {released && (
          <p className="notice" role="status">Novrin was removed from this phone. You can uninstall Novrin Kids from the phone&apos;s Settings, then remove the device below.</p>
        )}
        {d.owner_status === "pending" && (
          <div className="card-foot">
            <p>Waiting to be set up. Get a new code to link it, or cancel it if you added it by mistake.</p>
            <NewCodeButton deviceId={d.id} />
            <DeletePendingButton deviceId={d.id} />
          </div>
        )}
      </section>

      {controllable && <CommandPanel deviceId={d.id} deviceName={name} />}

      {controllable && d.platform === "android" && (
        <section className="card" aria-labelledby="locate-title">
          <h2 id="locate-title">Where is it?</h2>
          <p className="muted">Location is only taken when you tap Locate. The phone must be online to answer.</p>
          {location.data && (
            <p>
              {locationText(location.data, now)}.{" "}
              <a href={mapUrl(location.data.lat, location.data.lng)} target="_blank" rel="noopener noreferrer">Open map</a>
            </p>
          )}
          <LocateButton deviceId={d.id} />
        </section>
      )}

      {d.owner_status !== "pending" && <>
      <div className="section-head">
        <h2>Manage device</h2>
        <p className="muted">For setting it up, or when it is offline, lost or replaced.</p>
      </div>
      {controllable && d.platform === "android" && d.owner_status === "active" && (
        <section className="card" aria-label="Setup mode">
          <SetupModePanel deviceId={d.id} />
        </section>
      )}
      {controllable && (
        <section className="card" aria-label="When the device is offline">
          <OfflineCode deviceId={d.id} />
          <SmsPanel deviceId={d.id} />
        </section>
      )}
      <OwnerActions deviceId={d.id} status={d.owner_status} canRelease={controllable && d.platform === "android" && d.owner_status === "active"} />
      </>}

      <div className="section-head"><h2>Command history</h2></div>
      {commands.data.length === 0 ? <div className="card"><p className="muted">No commands sent yet.</p></div> : (
        <ul className="list card flush">
          {commands.data.map((c) => {
            const s = COMMAND_STATUS[c.status] ?? { label: c.status, tone: "muted" };
            return (
              <li key={c.id} className="list-row">
                <span className="list-main">
                  <span>{describeCommand(c.kind, (c.payload ?? {}) as Record<string, unknown>)}</span>
                  <span className="muted">{relativeTime(c.created_at, now)}</span>
                </span>
                <span className={`status ${s.tone}`}>{s.label}</span>
              </li>
            );
          })}
        </ul>
      )}
    </>
  );
}
