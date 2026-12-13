import { Suspense, type ReactNode } from "react";
import Link from "next/link";
import { requireParent } from "@/lib/dal";
import { MAX_MB, NETWORKS, WEEKDAYS, dayLimit, formatMb, lagosDate, usageByApp, type DataRuleValue, type Network, type StoredRule } from "@/lib/data-rules";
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
const href = (child: string, network: string) => `/data?${new URLSearchParams({ child, network })}`;
const NETWORK_LABEL: Record<Network, string> = { mobile: "Mobile data", wifi: "Wi-Fi" };

async function Data({ searchParams }: { searchParams: PageProps<"/data">["searchParams"] }) {
  const sp = await searchParams;
  const { supabase } = await requireParent();
  const children = await supabase.from("child").select("id, name").order("created_at");
  if (children.error) throw new Error(children.error.message);
  if (children.data.length === 0) return <div className="card"><p>Add a child first, then set their data limits here.</p></div>;

  const child = children.data.find((c) => c.id === one(sp.child)) ?? children.data[0];
  const network = (NETWORKS.find((n) => n === one(sp.network)) ?? "mobile") as Network;
  const today = lagosDate(new Date());
  const [rulesRes, usageRes] = await Promise.all([
    supabase.from("data_rule").select("id, kind, network, app, on_date, weekday, limit_mb, time_window").eq("child_id", child.id).eq("network", network),
    supabase.from("data_usage").select("app, bytes").eq("child_id", child.id).eq("network", network).eq("day", today),
  ]);
  if (rulesRes.error) throw new Error(rulesRes.error.message);
  if (usageRes.error) throw new Error(usageRes.error.message);
  const rules = rulesRes.data as StoredRule[];
  const of = (k: DataRuleValue["kind"]) => rules.filter((r) => r.kind === k);
  const usage = usageByApp(usageRes.data);
  const usedMb = (app: string) => usage.find((u) => u.app === app)?.mb ?? 0;
  const total = usage.reduce((a, u) => a + u.mb, 0);
  const limitToday = dayLimit(rules, today);

  const save = saveDataRule.bind(null, child.id);
  const hidden = (kind: string) => (<><input type="hidden" name="kind" value={kind} /><input type="hidden" name="network" value={network} /></>);
  const mbInput = (id: string, value?: number | null) => (
    <input id={id} name="limit_mb" type="number" inputMode="numeric" min={0} max={MAX_MB} step={1} required defaultValue={value ?? undefined} />
  );
  const remove = (r: StoredRule, label: ReactNode) => (
    <li key={r.id} className="list-row">
      <span className="list-main">{label}</span>
      <form action={removeDataRule}>
        <input type="hidden" name="id" value={r.id} /><input type="hidden" name="child_id" value={child.id} /><input type="hidden" name="network" value={network} />
        <SubmitButton label="Remove" className="btn secondary small" />
      </form>
    </li>
  );
  const rows = (items: ReactNode[]) => (items.length > 0 ? <ul className="list flush-in">{items}</ul> : null);

  return (
    <>
      <Notice code={sp.notice} />
      <div className="chips">
        {children.data.map((c) => <Link key={c.id} href={href(c.id, network)} aria-current={c.id === child.id}>{c.name}</Link>)}
      </div>
      <div className="chips">
        {NETWORKS.map((n) => <Link key={n} href={href(child.id, n)} aria-current={n === network}>{NETWORK_LABEL[n]}</Link>)}
      </div>

      <h2>Used today</h2>
      <div className="card">
        <p className="big-num">{formatMb(total)}</p>
        <p className="muted">{limitToday ? `of ${formatMb(limitToday.limit_mb)} today` : "today (no daily limit)"}</p>
        {usage.length === 0 ? <p className="muted">No {NETWORK_LABEL[network].toLowerCase()} used today yet.</p> : (
          <table className="table">
            <thead><tr><th scope="col">App</th><th scope="col" className="num">Used</th></tr></thead>
            <tbody>
              {usage.map((u) => <tr key={u.app}><td>{u.app}</td><td className="num">{formatMb(u.mb)}</td></tr>)}
            </tbody>
          </table>
        )}
      </div>

      {network === "mobile" && (
        <>
          <h2>Strict mode</h2>
          <div className="card">
            <p className="muted">Once you allow at least one app here, only allowed apps may use mobile data. Novrin, calls, SMS and Android itself always work. Add WhatsApp (com.whatsapp) here if the child needs it.</p>
            {of("strict_allow").length === 0 && <p className="muted">Strict mode is off: no apps are listed yet, so every app may use mobile data within your limits.</p>}
            {rows(of("strict_allow").map((r) => remove(r, r.app)))}
          </div>
          <ActionForm action={save} submitLabel="Allow app">
            {hidden("strict_allow")}
            <label htmlFor="strict_app">App name</label>
            <input id="strict_app" name="app" type="text" required maxLength={100} pattern="[A-Za-z0-9._\-]+" placeholder="com.whatsapp" />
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
        {rows(of("per_app").map((r) => remove(r, `${r.app}: ${formatMb(usedMb(r.app ?? ""))} of ${formatMb(r.limit_mb ?? 0)} today`)))}
      </div>
      <ActionForm action={save} submitLabel="Save app limit">
        {hidden("per_app")}
        <label htmlFor="per_app">App name</label>
        <input id="per_app" name="app" type="text" required maxLength={100} pattern="[A-Za-z0-9._\-]+" placeholder="com.google.android.youtube" />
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
