"use client";
import { useActionState, useState } from "react";
import { MailIcon } from "@/components/icons";
import { sendMagicLink, verifyCode, type CodeState, type LoginState } from "./actions";

export function LoginForm() {
  // A new key starts again from the email field ("Use a different email").
  const [round, setRound] = useState(0);
  return <EmailStep key={round} onRestart={() => setRound((r) => r + 1)} />;
}

function EmailStep({ onRestart }: { onRestart: () => void }) {
  const [state, action, pending] = useActionState<LoginState, FormData>(sendMagicLink, {});
  if (state.sent) return <CodeStep email={state.sent} onRestart={onRestart} />;
  return (
    <form action={action}>
      <p className="step">Step 1 of 2</p>
      <h2>Sign in with your email</h2>
      <label htmlFor="email">Email address</label>
      <input id="email" name="email" type="email" autoComplete="email" inputMode="email" placeholder="you@example.com" required
        aria-describedby={state.error ? "email-error" : undefined} />
      {state.error && <p id="email-error" className="error" role="alert">{state.error}</p>}
      <button className="btn block" disabled={pending}>{pending ? "Sending…" : "Send me a sign-in link"}</button>
    </form>
  );
}

/** After the email is sent: the 6-digit code from it, for when the link opens in another browser or app. */
function CodeStep({ email, onRestart }: { email: string; onRestart: () => void }) {
  const [state, action, pending] = useActionState<CodeState, FormData>(verifyCode, {});
  return (
    <>
      <p className="step">Step 2 of 2</p>
      <h2>Check your email</h2>
      <p className="notice"><MailIcon size={20} /> <span>We have sent a sign-in email to <strong>{email}</strong>.</span></p>
      <form action={action}>
        <input type="hidden" name="email" value={email} />
        <label htmlFor="code">Enter the 6-digit code from the email, or tap the link in it</label>
        <input id="code" name="code" type="text" className="otp" inputMode="numeric" autoComplete="one-time-code" placeholder="••••••"
          pattern="\s*(\d\s*){6}" maxLength={9} required aria-describedby={state.error ? "code-error" : undefined} />
        {state.error && <p id="code-error" className="error" role="alert">{state.error}</p>}
        <button className="btn block" disabled={pending}>{pending ? "Checking…" : "Sign in"}</button>
      </form>
      <button type="button" className="btn secondary block" onClick={onRestart}>Use a different email</button>
    </>
  );
}
