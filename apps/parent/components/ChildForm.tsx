"use client";
import { useActionState, useState } from "react";
import { CHOOSE_GROUP_LABELS, type SubjectOption } from "@/lib/child-form";

export type ChildFormValues = { name: string; birth_year: string; profile_type: string; class_level: string; subjectIds: string[] };
export type ChildFormState = { errors?: Record<string, string>; values?: ChildFormValues; seq: number };

type Props = {
  action: (prev: ChildFormState, form: FormData) => Promise<ChildFormState>;
  classLevels: { code: string; name: string }[];
  subjects: SubjectOption[];
  initial: ChildFormValues;
  submitLabel: string;
};

export function ChildForm({ action, classLevels, subjects, initial, submitLabel }: Props) {
  const [state, formAction, pending] = useActionState(action, { seq: 0 });
  // Remount with the submitted values after a failed save, so the parent does not retype everything.
  return <Fields key={state.seq} {...{ formAction, pending, classLevels, subjects, submitLabel }} values={state.values ?? initial} errors={state.errors ?? {}} />;
}

function Fields({ formAction, pending, classLevels, subjects, submitLabel, values, errors }: Omit<Props, "action" | "initial"> & {
  formAction: (f: FormData) => void; pending: boolean; values: ChildFormValues; errors: Record<string, string>;
}) {
  const [classLevel, setClassLevel] = useState(values.class_level);
  const ofClass = subjects.filter((s) => s.class_level === classLevel);
  const core = ofClass.filter((s) => s.category === "core");
  const groups = [...new Set(ofClass.map((s) => s.choose_group).filter((g): g is string => !!g))];
  const optional = ofClass.filter((s) => s.category === "optional" && !s.choose_group);
  const err = (k: string) => (errors[k] ? <p className="error">{errors[k]}</p> : null);

  return (
    <form action={formAction} className="card">
      <section className="panel-section" aria-labelledby="sec-details">
      <h2 id="sec-details">Details</h2>
      <label htmlFor="name">Child&apos;s name</label>
      <input id="name" name="name" type="text" defaultValue={values.name} required maxLength={60} />
      {err("name")}

      <label htmlFor="birth_year">Year of birth (optional)</label>
      <input id="birth_year" name="birth_year" type="number" inputMode="numeric" defaultValue={values.birth_year} min={2000} max={2100} />
      {err("birth_year")}

      <fieldset>
        <legend>Profile</legend>
        <label className="choice"><input type="radio" name="profile_type" value="senior" defaultChecked={values.profile_type === "senior"} required /> Senior (reads well, JSS and above)</label>
        <label className="choice"><input type="radio" name="profile_type" value="early" defaultChecked={values.profile_type === "early"} /> Early (KG and lower primary, simpler screens)</label>
        {err("profile_type")}
      </fieldset>
      </section>

      <section className="panel-section" aria-labelledby="sec-class">
      <h2 id="sec-class">Class</h2>
      <label htmlFor="class_level">Class</label>
      <select id="class_level" name="class_level" value={classLevel} onChange={(e) => setClassLevel(e.target.value)} required>
        <option value="" disabled>Choose a class</option>
        {classLevels.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
      </select>
      {err("class_level")}

      {classLevel && ofClass.length === 0 && (
        <p className="muted">Subjects for this class are not loaded yet. You can still add the child; subjects will come later.</p>
      )}
      </section>

      {ofClass.length > 0 && (
      <section className="panel-section" aria-labelledby="sec-subjects">
      <h2 id="sec-subjects">Subjects</h2>
      {core.length > 0 && (
        <p className="muted">Subjects for 2026/2027. Every child in this class takes: {core.map((s) => s.name).join(", ")}.</p>
      )}
      {groups.map((g) => (
        <fieldset key={g}>
          <legend>{CHOOSE_GROUP_LABELS[g] ?? g} (choose one)</legend>
          {ofClass.filter((s) => s.choose_group === g).map((s) => (
            <label key={s.id} className="choice">
              <input type="radio" name={`pick_${g}`} value={s.id} defaultChecked={values.subjectIds.includes(s.id)} required /> {s.name}
            </label>
          ))}
          {err(`pick_${g}`)}
        </fieldset>
      ))}
      {optional.length > 0 && (
        <fieldset>
          <legend>Optional subjects</legend>
          {optional.map((s) => (
            <label key={s.id} className="choice">
              <input type="checkbox" name="optional" value={s.id} defaultChecked={values.subjectIds.includes(s.id)} /> {s.name}
            </label>
          ))}
          {err("optional")}
        </fieldset>
      )}
      </section>
      )}
      {err("form")}
      <p><button className="btn" disabled={pending}>{pending ? "Saving…" : submitLabel}</button></p>
    </form>
  );
}
