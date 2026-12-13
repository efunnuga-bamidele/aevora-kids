"use client";
import { useActionState, useState } from "react";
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
      <label htmlFor="email">Email address</label>
      <input id="email" name="email" type="email" autoComplete="email" required />
      {state.error && <p className="error">{state.error}</p>}
      <p><button className="btn" disabled={pending}>{pending ? "Sending…" : "Send me a sign-in link"}</button></p>
    </form>
  );
}

/** After the email is sent: the 6-digit code from it, for when the link opens in another browser or app. */
function CodeStep({ email, onRestart }: { email: string; onRestart: () => void }) {
  const [state, action, pending] = useActionState<CodeState, FormData>(verifyCode, {});
  return (
    <>
      <p className="notice">We have sent a sign-in email to <strong>{email}</strong>.</p>
      <form action={action}>
        <input type="hidden" name="email" value={email} />
        <label htmlFor="code">Enter the 6-digit code from the email, or tap the link in it</label>
        <input id="code" name="code" type="text" className="otp" inputMode="numeric" autoComplete="one-time-code"
          pattern="\s*(\d\s*){6}" maxLength={9} required aria-describedby={state.error ? "code-error" : undefined} />
        {state.error && <p id="code-error" className="error" role="alert">{state.error}</p>}
        <p><button className="btn" disabled={pending}>{pending ? "Checking…" : "Sign in"}</button></p>
      </form>
      <p><button type="button" className="btn secondary" onClick={onRestart}>Use a different email</button></p>
    </>
  );
}
