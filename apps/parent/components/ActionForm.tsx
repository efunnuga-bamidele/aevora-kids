"use client";
import { useActionState, type ReactNode } from "react";
import { useFormStatus } from "react-dom";

/** What a validating server action returns when it does not redirect. */
export type ActionState = { errors?: Record<string, string> };

/** A small form whose server action either redirects (success) or returns field errors, shown under the fields. */
export function ActionForm({ action, submitLabel, children, className = "card" }: {
  action: (prev: ActionState, form: FormData) => Promise<ActionState>;
  submitLabel: string;
  children: ReactNode;
  className?: string;
}) {
  const [state, formAction] = useActionState(action, {});
  return (
    <form action={formAction} className={className}>
      {children}
      {Object.entries(state.errors ?? {}).map(([k, msg]) => <p key={k} className="error">{msg}</p>)}
      <p><SubmitButton label={submitLabel} /></p>
    </form>
  );
}

/** Submit button that is disabled while its form is being sent, so a tap is not sent twice. */
export function SubmitButton({ label, className = "btn", name, value }: { label: string; className?: string; name?: string; value?: string }) {
  const { pending } = useFormStatus();
  return <button className={className} disabled={pending} name={name} value={value}>{label}</button>;
}
