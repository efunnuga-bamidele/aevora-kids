import { Suspense, type ReactNode } from "react";
import Link from "next/link";
import { requireParent } from "@/lib/dal";
import {
  MAX_MB, NETWORKS, WEEKDAYS, allowRows, appLabels, appName, dayLimit, formatMb, lagosDate, usageByApp,
  type DataRuleValue, type Network, type StoredRule,
} from "@/lib/data-rules";
import { DEFAULT_CONTROLS, appRows, isShown } from "@/lib/device-controls";
import { ActionForm, SubmitButton } from "@/components/ActionForm";
import { Notice } from "@/components/Notice";
import { removeDataRule, saveDataRule } from "./actions";

export default function DataPage({ searchParams }: PageProps<"/data">) {
  return (
    <>
      <h1>Data limits</h1>
      <Suspense fallback={<p className="muted">Loading…</p>}><Data searchParams={searchParams} /></Suspense>
    </>
  );
}

const one = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);
const href = (child: string, network: string, system = false) =>
  `/data?${new URLSearchParams({ child, network, ...(system ? { system: "1" } : {}) })}`;
const NO_APPS_YET = "The phone sends its app list the next time it connects (on Wi-Fi). You can still type an app's name below.";
const NETWORK_LABEL: Record<Network, string> = { mobile: "Mobile data", wifi: "Wi-Fi" };

async function Data({ searchParams }: { searchParams: PageProps<"/data">["searchParams"] }) {
  const sp = await searchParams;
  const { supabase } = await requireParent();
  const children = await supabase.from("child").select("id, name").order("created_at");
  if (children.error) throw new Error(children.error.message);
  if (children.data.length === 0) return <div className="card"><p>Add a child first, then set their data limits here.</p></div>;

  const child = children.data.find((c) => c.id === one(sp.child)) ?? children.data[0];
  const network = (NETWORKS.find((n) => n === one(sp.network)) ?? "mobile") as Network;
  const showSystem = one(sp.system) === "1";
  const today = lagosDate(new Date());
  const [rulesRes, usageRes, devicesRes] = await Promise.all([
    supabase.from("data_rule").select("id, kind, network, app, on_date, weekday, limit_mb, time_window").eq("child_id", child.id).eq("network", network),
    supabase.from("data_usage").select("app, bytes").eq("child_id", child.id).eq("network", network).eq("day", today),
    supabase.from("device").select("id").eq("child_id", child.id),
  ]);
  if (rulesRes.error) throw new Error(rulesRes.error.message);
  if (usageRes.error) throw new Error(usageRes.error.message);
  if (devicesRes.error) throw new Error(devicesRes.error.message);
  const ids = devicesRes.data.map((d) => d.id);
  const appsRes = ids.length
    ? await supabase.from("device_app").select("package, label, system").in("device_id", ids)
    : { data: [], error: null };
  if (appsRes.error) throw new Error(appsRes.error.message);
  const labels = appLabels(appsRes.data);
  const name = (pkg: string | null) => appName(labels, pkg ?? "");
  const noAppsYet = appsRes.data.length === 0;
  const rules = rulesRes.data as StoredRule[];
  const of = (k: DataRuleValue["kind"]) => rules.filter((r) => r.kind === k);
  const usage = usageByApp(usageRes.data);
  const usedMb = (app: string) => usage.find((u) => u.app === app)?.mb ?? 0;
  const total = usage.reduce((a, u) => a + u.mb, 0);
  const limitToday = dayLimit(rules, today);
  const allowed = of("strict_allow");
  const strictApps = allowRows(appsRes.data, allowed);
  const strictShown = strictApps.filter((a) => isShown(a, showSystem) || a.ruleId !== null);
  const pickable = appRows(appsRes.data, DEFAULT_CONTROLS).filter((a) => isShown(a, showSystem));
  const hiddenSystem = strictApps.length - strictShown.length;
  const systemLink = showSystem
    ? <p><Link href={href(child.id, network, false)}>Hide system apps</Link></p>
    : hiddenSystem > 0 && <p><Link href={href(child.id, network, true)}>Show system apps ({hiddenSystem})</Link></p>;

  const save = saveDataRule.bind(null, child.id);
  const hidden = (kind: string) => (
    <><input type="hidden" name="kind" value={kind} /><input type="hidden" name="network" value={network} />{showSystem && <input type="hidden" name="system" value="1" />}</>
  );
  const mbInput = (id: string, value?: number | null) => (
    <input id={id} name="limit_mb" type="number" inputMode="numeric" min={0} max={MAX_MB} step={1} required defaultValue={value ?? undefined} />
  );
  const remove = (r: StoredRule, label: ReactNode) => (
    <li key={r.id} className="list-row">
      <span className="list-main">{label}</span>
      <form action={removeDataRule}>
        <input type="hidden" name="id" value={r.id} /><input type="hidden" name="child_id" value={child.id} /><input type="hidden" name="network" value={network} />
        {showSystem && <input type="hidden" name="system" value="1" />}
        <SubmitButton label="Remove" className="btn secondary small" />
      </form>
    </li>
  );
  const rows = (items: ReactNode[]) => (items.length > 0 ? <ul className="list flush-in">{items}</ul> : null);

  return (
    <>
      <Notice code={sp.notice} />
      <div className="chips">
        {children.data.map((c) => <Link key={c.id} href={href(c.id, network, showSystem)} aria-current={c.id === child.id}>{c.name}</Link>)}
      </div>
      <div className="chips">
        {NETWORKS.map((n) => <Link key={n} href={href(child.id, n, showSystem)} aria-current={n === network}>{NETWORK_LABEL[n]}</Link>)}
      </div>

      <h2>Used today</h2>
      <div className="card">
        <p className="big-num">{formatMb(total)}</p>
        <p className="muted">{limitToday ? `of ${formatMb(limitToday.limit_mb)} today` : "today (no daily limit)"}</p>
        {usage.length === 0 ? <p className="muted">No {NETWORK_LABEL[network].toLowerCase()} used today yet.</p> : (
          <table className="table">
            <thead><tr><th scope="col">App</th><th scope="col" className="num">Used</th></tr></thead>
            <tbody>
              {usage.map((u) => <tr key={u.app}><td>{name(u.app)}</td><td className="num">{formatMb(u.mb)}</td></tr>)}
            </tbody>
          </table>
        )}
      </div>

      {network === "mobile" && (
        <>
          <h2>Strict mode</h2>
          <div className="card">
            <p className="muted">Once you allow at least one app here, only allowed apps may use mobile data. Novrin, calls, SMS and Android itself always work. Allow WhatsApp too if the child needs it.</p>
            {allowed.length === 0
              ? <p className="muted">Strict mode is off: no apps are allowed yet, so every app may use mobile data within your limits.</p>
              : <p className="muted">Strict mode is on: only the {allowed.length === 1 ? "1 allowed app" : `${allowed.length} allowed apps`} can use mobile data.</p>}
            {noAppsYet && <p className="muted">{NO_APPS_YET}</p>}
            {systemLink}
          </div>
          {strictShown.length > 0 && (
            <ul className="list card flush">
              {strictShown.map((a) => (
                <li key={a.package} className="list-row">
                  <span className="list-main">
                    <strong>{a.label || a.package}</strong><br />
                    <small className="muted">{a.package}{a.installed ? "" : " (not installed)"}{a.ruleId ? " · allowed on mobile data" : ""}</small>
                  </span>
                  {a.ruleId ? (
                    <form action={removeDataRule}>
                      <input type="hidden" name="id" value={a.ruleId} /><input type="hidden" name="child_id" value={child.id} /><input type="hidden" name="network" value={network} />
                      {showSystem && <input type="hidden" name="system" value="1" />}
                      <SubmitButton label="Stop allowing" className="btn secondary small" />
                    </form>
                  ) : (
                    <ActionForm action={save} submitLabel="Allow on mobile data" className="">
                      {hidden("strict_allow")}
                      <input type="hidden" name="app" value={a.package} />
                    </ActionForm>
                  )}
                </li>
              ))}
            </ul>
          )}
          <ActionForm action={save} submitLabel="Allow app">
            {hidden("strict_allow")}
            <label htmlFor="strict_app">Add an app that isn&apos;t installed</label>
            <input id="strict_app" name="app" type="text" required maxLength={100} pattern="[A-Za-z0-9._\-]+" autoCapitalize="none" spellCheck={false} placeholder="com.whatsapp" />
            <p className="muted">The name in its Play Store link after id=, e.g. com.whatsapp</p>
          </ActionForm>
        </>
      )}

      <h2>Daily, weekly and monthly limits</h2>
      {(["daily", "weekly", "monthly"] as const).map((k) => {
        const r = of(k)[0];
        const title = { daily: "Every day", weekly: "Each week (Monday to Sunday)", monthly: "Each month" }[k];
        return (
          <ActionForm key={k} action={save} submitLabel={r ? "Update" : "Set limit"}>
            {hidden(k)}
            <label htmlFor={`mb_${k}`}>{title} (MB)</label>
            {mbInput(`mb_${k}`, r?.limit_mb)}
            {r && <p className="muted">Now {formatMb(r.limit_mb ?? 0)}.</p>}
          </ActionForm>
        );
      })}
      {(["daily", "weekly", "monthly"] as const).some((k) => of(k).length) && (
        <div className="card">{rows((["daily", "weekly", "monthly"] as const).flatMap((k) => of(k).map((r) => remove(r, `${k[0].toUpperCase()}${k.slice(1)}: ${formatMb(r.limit_mb ?? 0)}`))))}</div>
      )}

      <h2>Day of the week</h2>
      <div className="card">
        <p className="muted">Replaces the daily limit on that day.</p>
        {rows(of("weekday").sort((a, b) => (a.weekday ?? 0) - (b.weekday ?? 0)).map((r) => remove(r, `${WEEKDAYS[(r.weekday ?? 1) - 1]}: ${formatMb(r.limit_mb ?? 0)}`)))}
      </div>
      <ActionForm action={save} submitLabel="Save day">
        {hidden("weekday")}
        <label htmlFor="weekday">Day</label>
        <select id="weekday" name="weekday" required defaultValue="">
          <option value="" disabled>Choose a day</option>
          {WEEKDAYS.map((d, i) => <option key={d} value={i + 1}>{d}</option>)}
        </select>
        <label htmlFor="mb_weekday">Limit (MB)</label>
        {mbInput("mb_weekday")}
      </ActionForm>

      <h2>Specific dates</h2>
      <div className="card">
        <p className="muted">Replaces the daily and day-of-week limits on that date.</p>
        {rows(of("date").sort((a, b) => (a.on_date ?? "").localeCompare(b.on_date ?? "")).map((r) => remove(r, `${r.on_date}: ${formatMb(r.limit_mb ?? 0)}`)))}
      </div>
      <ActionForm action={save} submitLabel="Save date">
        {hidden("date")}
        <label htmlFor="on_date">Date</label>
        <input id="on_date" name="on_date" type="date" required min={today} />
        <label htmlFor="mb_date">Limit (MB)</label>
        {mbInput("mb_date")}
      </ActionForm>

      <h2>Per-app limits</h2>
      <div className="card">
        {of("per_app").length === 0 && <p className="muted">No per-app limits.</p>}
        {noAppsYet && <p className="muted">{NO_APPS_YET}</p>}
        {rows(of("per_app").map((r) => remove(r, `${name(r.app)}: ${formatMb(usedMb(r.app ?? ""))} of ${formatMb(r.limit_mb ?? 0)} today`)))}
      </div>
      <ActionForm action={save} submitLabel="Save app limit">
        {hidden("per_app")}
        {pickable.length > 0 && (
          <>
            <label htmlFor="per_app_pick">App</label>
            <select id="per_app_pick" name="pick" defaultValue="">
              <option value="">Choose an app</option>
              {pickable.map((a) => <option key={a.package} value={a.package}>{a.label || a.package}</option>)}
            </select>
          </>
        )}
        <label htmlFor="per_app">{pickable.length > 0 ? "Not in the list? Type its name instead" : "App name"}</label>
        <input id="per_app" name="app" type="text" required={pickable.length === 0} maxLength={100} pattern="[A-Za-z0-9._\-]+" autoCapitalize="none" spellCheck={false} placeholder="com.google.android.youtube" />
        <label htmlFor="mb_app">Limit per day (MB)</label>
        {mbInput("mb_app")}
      </ActionForm>

      <h2>Allowed times</h2>
      <div className="card">
        <p className="muted">If you add times, {NETWORK_LABEL[network].toLowerCase()} only works inside them (from the start time up to, not including, the end time).</p>
        {rows(of("window").sort((a, b) => (a.time_window?.from ?? "").localeCompare(b.time_window?.from ?? "")).map((r) => remove(r, `${r.time_window?.from} to ${r.time_window?.to}`)))}
      </div>
      <ActionForm action={save} submitLabel="Add time">
        {hidden("window")}
        <label htmlFor="from">From</label>
        <input id="from" name="from" type="time" required />
        <label htmlFor="to">To</label>
        <input id="to" name="to" type="time" required />
      </ActionForm>
    </>
  );
}
