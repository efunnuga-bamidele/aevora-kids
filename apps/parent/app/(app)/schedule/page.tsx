import { Suspense } from "react";
import Link from "next/link";
import { requireParent } from "@/lib/dal";
import {
  CATEGORIES, MAX_CAP_MINUTES, SLOT_KINDS, categoryRows, isCategoryShown, parseCaps, parseCategories, parseSlots, pastMidnight,
  type Category, type Slot, type SlotKind,
} from "@/lib/schedule-rules";
import { ActionForm, SubmitButton } from "@/components/ActionForm";
import { Notice } from "@/components/Notice";
import { removeSlot, saveSchedule } from "./actions";

export default function SchedulePage({ searchParams }: PageProps<"/schedule">) {
  return (
    <>
      <h1>Schedule and apps</h1>
      <Suspense fallback={<p className="muted">Loading…</p>}><Schedule searchParams={searchParams} /></Suspense>
    </>
  );
}

const one = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);
const href = (child: string, system: boolean) => `/schedule?${new URLSearchParams({ child, ...(system ? { system: "1" } : {}) })}`;
const DAYS = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]; // index + 1 = weekday

const KIND: Record<SlotKind, { label: string; rule: string }> = {
  bedtime: { label: "Bedtime", rule: "Only phone, SMS and Always apps work." },
  quiet: { label: "Quiet time (dinner, siesta)", rule: "Only phone, SMS and Always apps work." },
  school: { label: "School", rule: "Only Always and Study apps work." },
  homework: { label: "Homework", rule: "Only Always and Study apps work." },
  free: { label: "Free time", rule: "Always and Study apps work, and Fun apps until the day's fun time is used up." },
};
const CATEGORY_LABEL: Record<Category, string> = { always: "Always", study: "Study", fun: "Fun", blocked: "Blocked" };

const dayList = (days: number[]) => (days.length === 7 ? "Every day" : days.map((d) => DAYS[d - 1]).join(", "));
const slotTime = (s: Slot) => `${s.from} until ${s.to}${pastMidnight(s) ? " next day" : ""}`;

async function Schedule({ searchParams }: { searchParams: PageProps<"/schedule">["searchParams"] }) {
  const sp = await searchParams;
  const { supabase } = await requireParent();
  const children = await supabase.from("child").select("id, name").order("created_at");
  if (children.error) throw new Error(children.error.message);
  if (children.data.length === 0) return <div className="card"><p>Add a child first, then set their schedule here.</p></div>;

  const child = children.data.find((c) => c.id === one(sp.child)) ?? children.data[0];
  const showSystem = one(sp.system) === "1";
  const [rulesRes, devicesRes] = await Promise.all([
    supabase.from("rule_set").select("modes, app_categories, daily_caps").eq("child_id", child.id).maybeSingle(),
    supabase.from("device").select("id").eq("child_id", child.id),
  ]);
  if (rulesRes.error) throw new Error(rulesRes.error.message);
  if (devicesRes.error) throw new Error(devicesRes.error.message);
  const ids = devicesRes.data.map((d) => d.id);
  const appsRes = ids.length
    ? await supabase.from("device_app").select("package, label, system").in("device_id", ids)
    : { data: [], error: null };
  if (appsRes.error) throw new Error(appsRes.error.message);

  const caps = parseCaps(rulesRes.data?.daily_caps);
  const slots = parseSlots(rulesRes.data?.modes).sort((a, b) => a.from.localeCompare(b.from) || a.days[0] - b.days[0]);
  const apps = categoryRows(appsRes.data, parseCategories(rulesRes.data?.app_categories));
  const shown = apps.filter((a) => isCategoryShown(a, showSystem));
  const hiddenSystem = apps.length - shown.length;

  const save = saveSchedule.bind(null, child.id);
  const remove = removeSlot.bind(null, child.id);
  const hidden = (change: string) => (
    <><input type="hidden" name="change" value={change} />{showSystem && <input type="hidden" name="system" value="1" />}</>
  );
  // Empty means no limit: the fun cap is opt-in (SHARED_RULES §4.1).
  const minutesInput = (name: string, value: number | null) => (
    <input id={name} name={name} type="number" inputMode="numeric" min={0} max={MAX_CAP_MINUTES} step={1} placeholder="No limit" defaultValue={value ?? ""} />
  );
  const capText = (value: number | null) => (value === null ? "No limit" : `${value} minutes`);
  const categorySelect = (id: string, value: Category) => (
    <select id={id} name="category" defaultValue={value}>
      {CATEGORIES.map((c) => <option key={c} value={c}>{CATEGORY_LABEL[c]}</option>)}
    </select>
  );

  return (
    <>
      <Notice code={sp.notice} />
      <div className="chips">
        {children.data.map((c) => <Link key={c.id} href={href(c.id, showSystem)} aria-current={c.id === child.id}>{c.name}</Link>)}
      </div>
      <p className="muted">These apply to all of {child.name}&apos;s phones. A phone picks up a change the next time it connects.</p>

      <h2>Fun time per day</h2>
      <ActionForm action={save} submitLabel="Save">
        {hidden("caps")}
        <p className="muted">Fun apps (games, videos…) can be used for this long each day in Free time, plus any Bonus you send. Leave a box empty for no limit. Studying will add more once lessons are ready.</p>
        <label htmlFor="fun_school_day">School days, Monday to Friday (minutes) · now: {capText(caps.fun_school_day)}</label>
        {minutesInput("fun_school_day", caps.fun_school_day)}
        <label htmlFor="fun_weekend">Weekend, Saturday and Sunday (minutes) · now: {capText(caps.fun_weekend)}</label>
        {minutesInput("fun_weekend", caps.fun_weekend)}
      </ActionForm>

      <h2>Schedule</h2>
      <div className="card">
        <p className="muted">At any time outside the times below, it is Free time. If two times overlap, the stricter one wins.</p>
        <ul>
          {SLOT_KINDS.map((k) => <li key={k}><strong>{KIND[k].label}:</strong> {KIND[k].rule}</li>)}
        </ul>
        {slots.length > 0 && (
          <ul className="list flush-in">
            {slots.map((s, i) => (
              <li key={i} className="list-row">
                <span className="list-main"><strong>{KIND[s.kind].label}</strong><br /><small className="muted">{dayList(s.days)}, {slotTime(s)}</small></span>
                <form action={remove}>
                  <input type="hidden" name="change" value="remove_slot" />
                  <input type="hidden" name="kind" value={s.kind} />
                  {s.days.map((d) => <input key={d} type="hidden" name="days" value={d} />)}
                  <input type="hidden" name="from" value={s.from} />
                  <input type="hidden" name="to" value={s.to} />
                  <SubmitButton label="Remove" className="btn secondary small" />
                </form>
              </li>
            ))}
          </ul>
        )}
      </div>
      <ActionForm action={save} submitLabel="Add time">
        {hidden("add_slot")}
        <label htmlFor="kind">Kind of time</label>
        <select id="kind" name="kind" required defaultValue="bedtime">
          {SLOT_KINDS.map((k) => <option key={k} value={k}>{KIND[k].label}</option>)}
        </select>
        <fieldset>
          <legend>Days it starts on</legend>
          {DAYS.map((d, i) => <label key={d} className="choice"><input type="checkbox" name="days" value={i + 1} /> {d}</label>)}
        </fieldset>
        <label htmlFor="from">From</label>
        <input id="from" name="from" type="time" required />
        <label htmlFor="to">To</label>
        <input id="to" name="to" type="time" required />
        <p className="muted">If the end time is earlier than the start time, it runs past midnight, e.g. 21:00 to 06:00 ends at 06:00 the next morning.</p>
      </ActionForm>

      <h2>App categories</h2>
      <div className="card">
        <p className="muted">Always: works at all times except when the phone is locked. Study: works except at bedtime and quiet time. Fun: only in Free time, within the day&apos;s fun time. Blocked: never works. Apps you have not set are Fun.</p>
        <p className="muted">Phone, SMS, contacts and clock always work.</p>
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
                {hidden("category")}
                <input type="hidden" name="package" value={a.package} />
                <p>
                  <strong>{a.label || a.package}</strong><br />
                  <small className="muted">{a.package}{a.installed ? "" : " (not installed)"}</small>
                </p>
                <label htmlFor={`cat_${a.package}`}>Category</label>
                {categorySelect(`cat_${a.package}`, a.category)}
              </ActionForm>
            </li>
          ))}
        </ul>
      )}

      <h2>Set an app that isn&apos;t installed</h2>
      <ActionForm action={save} submitLabel="Save">
        {hidden("category")}
        <label htmlFor="new_package">Package name</label>
        <input id="new_package" name="package" type="text" required maxLength={255} autoCapitalize="none" spellCheck={false} placeholder="com.zhiliaoapp.musically" />
        <p className="muted">The name in its Play Store link after id=, e.g. com.zhiliaoapp.musically</p>
        <label htmlFor="new_category">Category</label>
        {categorySelect("new_category", "blocked")}
      </ActionForm>
    </>
  );
}
