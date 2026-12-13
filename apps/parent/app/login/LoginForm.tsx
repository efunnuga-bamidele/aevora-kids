"use client";
import { useActionState } from "react";
import { sendMagicLink, type LoginState } from "./actions";

export function LoginForm() {
  const [state, action, pending] = useActionState<LoginState, FormData>(sendMagicLink, {});
  if (state.sent) {
    return <p className="notice">We have sent a sign-in link to <strong>{state.sent}</strong>. Open it on this phone or computer to continue.</p>;
  }
  return (
    <form action={action}>
      <label htmlFor="email">Email address</label>
      <input id="email" name="email" type="email" autoComplete="email" required />
      {state.error && <p className="error">{state.error}</p>}
      <p><button className="btn" disabled={pending}>{pending ? "Sending…" : "Send me a sign-in link"}</button></p>
    </form>
  );
}
