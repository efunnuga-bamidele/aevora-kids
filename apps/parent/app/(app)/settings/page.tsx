import { Suspense } from "react";
import { requireParent } from "@/lib/dal";
import { ActionForm, SubmitButton } from "@/components/ActionForm";
import { Notice } from "@/components/Notice";
import { addParentNumber, removeParentNumber, setSmsCommands } from "./actions";

export default function SettingsPage({ searchParams }: PageProps<"/settings">) {
  return (
    <>
      <h1>Settings</h1>
      <Suspense fallback={<p className="muted">Loading…</p>}><Settings searchParams={searchParams} /></Suspense>
    </>
  );
}

async function Settings({ searchParams }: { searchParams: PageProps<"/settings">["searchParams"] }) {
  const sp = await searchParams;
  const { supabase } = await requireParent();
  const numbers = await supabase.from("parent_number").select("id, phone, can_send_sms_commands").order("phone");
  if (numbers.error) throw new Error(numbers.error.message);

  return (
    <>
      <Notice code={sp.notice} />
      <h2>Parent numbers</h2>
      <div className="card">
        <p className="muted">Your children&apos;s phones accept SMS commands (like NOVRIN LOCK) only from numbers here that are allowed to send them.</p>
        {numbers.data.length === 0 && <p className="muted">No numbers yet.</p>}
        {numbers.data.length > 0 && (
          <ul className="list flush-in">
            {numbers.data.map((n) => (
              <li key={n.id} className="list-row">
                <span className="list-main">
                  <strong>{n.phone}</strong>
                  <span className={n.can_send_sms_commands ? "status ok" : "status muted"}>{n.can_send_sms_commands ? "Can send SMS commands" : "No SMS commands"}</span>
                </span>
                <div className="btns">
                  <form action={setSmsCommands}>
                    <input type="hidden" name="id" value={n.id} />
                    <input type="hidden" name="can_send" value={n.can_send_sms_commands ? "off" : "on"} />
                    <SubmitButton label={n.can_send_sms_commands ? "Stop SMS commands" : "Allow SMS commands"} className="btn secondary small" />
                  </form>
                  <form action={removeParentNumber}>
                    <input type="hidden" name="id" value={n.id} />
                    <SubmitButton label="Remove" className="btn secondary small" />
                  </form>
                </div>
              </li>
            ))}
          </ul>
        )}
      </div>
      <ActionForm action={addParentNumber} submitLabel="Add number">
        <label htmlFor="phone">Phone number</label>
        <input id="phone" name="phone" type="tel" inputMode="tel" required maxLength={24} placeholder="0803 123 4567" autoComplete="tel" />
        <label className="choice"><input type="checkbox" name="can_send_sms_commands" defaultChecked /> Can send SMS commands</label>
      </ActionForm>
    </>
  );
}
