import { Suspense, type ReactNode } from "react";
import Link from "next/link";
import { requireParent } from "@/lib/dal";
import { appRows, isShown, parseDeviceControls, type AppState } from "@/lib/device-controls";
import { ActionForm } from "@/components/ActionForm";
import { Notice } from "@/components/Notice";
import { saveControl } from "./actions";

export default function ControlsPage({ searchParams }: PageProps<"/controls">) {
  return (
    <>
      <h1>Phone controls</h1>
      <Suspense fallback={<p className="muted">Loading…</p>}><Controls searchParams={searchParams} /></Suspense>
    </>
  );
}

const one = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);
const href = (child: string, system: boolean) => `/controls?${new URLSearchParams({ child, ...(system ? { system: "1" } : {}) })}`;
const APP_STATE_LABEL: Record<AppState, string> = { on: "On", off: "Off", banned: "Banned" };

async function Controls({ searchParams }: { searchParams: PageProps<"/controls">["searchParams"] }) {
  const sp = await searchParams;
  const { supabase } = await requireParent();
  const children = await supabase.from("child").select("id, name").order("created_at");
  if (children.error) throw new Error(children.error.message);
  if (children.data.length === 0) return <div className="card"><p>Add a child first, then set their phone controls here.</p></div>;

  const child = children.data.find((c) => c.id === one(sp.child)) ?? children.data[0];
  const showSystem = one(sp.system) === "1";
  const [rulesRes, devicesRes] = await Promise.all([
    supabase.from("rule_set").select("device_controls").eq("child_id", child.id).maybeSingle(),
    supabase.from("device").select("id").eq("child_id", child.id),
  ]);
  if (rulesRes.error) throw new Error(rulesRes.error.message);
  if (devicesRes.error) throw new Error(devicesRes.error.message);
  const ids = devicesRes.data.map((d) => d.id);
  const appsRes = ids.length
    ? await supabase.from("device_app").select("package, label, system").in("device_id", ids)
    : { data: [], error: null };
  if (appsRes.error) throw new Error(appsRes.error.message);

  const controls = parseDeviceControls(rulesRes.data?.device_controls);
  const apps = appRows(appsRes.data, controls);
  const shown = apps.filter((a) => isShown(a, showSystem));
  const hiddenSystem = apps.length - shown.length;

  const save = saveControl.bind(null, child.id);
  const hidden = (control: string) => (
    <><input type="hidden" name="control" value={control} />{showSystem && <input type="hidden" name="system" value="1" />}</>
  );
  const choices = (name: string, options: [string, string][], current: string): ReactNode =>
    options.map(([value, label]) => (
      <label key={value} className="choice"><input type="radio" name={name} value={value} defaultChecked={value === current} required /> {label}</label>
    ));
  const toggle = (control: "usb_file_transfer" | "camera" | "safe_browsing", title: string, yes: string, no: string, note?: ReactNode) => (
    <ActionForm action={save} submitLabel="Save">
      {hidden(control)}
      <fieldset>
        <legend>{title}</legend>
        {choices("value", [["true", yes], ["false", no]], String(controls[control]))}
      </fieldset>
      {note}
    </ActionForm>
  );

  return (
    <>
      <Notice code={sp.notice} />
      <div className="chips">
        {children.data.map((c) => <Link key={c.id} href={href(c.id, showSystem)} aria-current={c.id === child.id}>{c.name}</Link>)}
      </div>
      <p className="muted">These apply to all of {child.name}&apos;s phones. A phone picks up a change the next time it connects.</p>

      <h2>Installing apps</h2>
      <ActionForm action={save} submitLabel="Save">
        {hidden("installs")}
        <fieldset>
          <legend>New apps</legend>
          {choices("value", [["none", "No new apps"], ["store", "Play Store only"], ["all", "Play Store and app files"]], controls.installs)}
        </fieldset>
        <p className="muted">Novrin&apos;s own updates always work.</p>
      </ActionForm>

      <h2>Phone features</h2>
      {toggle("usb_file_transfer", "USB file transfer", "Allowed", "Blocked")}
      {toggle("camera", "Camera", "On", "Off")}
      {toggle("safe_browsing", "Safe browsing", "On", "Off", (
        <p className="muted">Blocks adult websites and turns on SafeSearch and YouTube Restricted Mode. If the phone loses internet after you turn this on, turn it off and tell us.</p>
      ))}

      <h2>Apps</h2>
      <div className="card">
        <p className="muted">Off: paused, the icon stays but it won&apos;t open. Banned: hidden, and hidden again if reinstalled. &quot;Can&apos;t be uninstalled&quot; stops the app being removed.</p>
        {apps.every((a) => !a.installed) && <p className="muted">The phone sends its app list the next time it connects.</p>}
        {showSystem
          ? <p><Link href={href(child.id, false)}>Hide system apps</Link></p>
          : hiddenSystem > 0 && <p><Link href={href(child.id, true)}>Show system apps ({hiddenSystem})</Link></p>}
      </div>
      {shown.length > 0 && (
        <ul className="list card flush">
          {shown.map((a) => (
            <li key={a.package}>
              <ActionForm action={save} submitLabel="Save" className="panel-section">
                {hidden("app")}
                <input type="hidden" name="package" value={a.package} />
                <p>
                  <strong>{a.label || a.package}</strong><br />
                  <small className="muted">{a.package}{a.installed ? "" : " (not installed)"}</small>
                </p>
                <fieldset>
                  <legend>State</legend>
                  {choices("state", (["on", "off", "banned"] as const).map((s) => [s, APP_STATE_LABEL[s]]), a.state)}
                </fieldset>
                <label className="choice"><input type="checkbox" name="protect" defaultChecked={a.protect} /> Can&apos;t be uninstalled</label>
              </ActionForm>
            </li>
          ))}
        </ul>
      )}

      <h2>Ban an app that isn&apos;t installed</h2>
      <ActionForm action={save} submitLabel="Ban app">
        {hidden("ban")}
        <label htmlFor="ban_package">Package name</label>
        <input id="ban_package" name="package" type="text" required maxLength={255} autoCapitalize="none" spellCheck={false} placeholder="com.zhiliaoapp.musically" />
        <p className="muted">The name in its Play Store link after id=, e.g. com.zhiliaoapp.musically</p>
      </ActionForm>
    </>
  );
}
