"use client";
import { useActionState } from "react";
import { createFamily, type OnboardingState } from "./actions";

export function OnboardingForm() {
  const [state, action, pending] = useActionState<OnboardingState, FormData>(createFamily, {});
  const e = state.errors ?? {};
  return (
    <form action={action}>
      <label htmlFor="family_name">Family name</label>
      <input id="family_name" name="family_name" type="text" placeholder="e.g. The Adeyemi Family" required maxLength={60} />
      {e.family_name && <p className="error">{e.family_name}</p>}
      <label htmlFor="parent_name">Your name</label>
      <input id="parent_name" name="parent_name" type="text" placeholder="e.g. Mummy Tolu" required maxLength={60} />
      {e.parent_name && <p className="error">{e.parent_name}</p>}
      {e.form && <p className="error">{e.form}</p>}
      <p><button className="btn" disabled={pending}>{pending ? "Creating…" : "Create my family"}</button></p>
    </form>
  );
}
