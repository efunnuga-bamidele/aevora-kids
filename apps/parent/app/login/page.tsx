import { Suspense } from "react";
import { LoginForm } from "./LoginForm";

export default function LoginPage({ searchParams }: PageProps<"/login">) {
  return (
    <main>
      <h1>Aevora Parent</h1>
      <div className="card">
        <p>Sign in with your email. We will send you a link; no password needed.</p>
        <Suspense fallback={null}><ErrorNote searchParams={searchParams} /></Suspense>
        <LoginForm />
        {/* GOOGLE SIGN-IN: add a "Continue with Google" button here (supabase.auth.signInWithOAuth,
            provider "google", redirectTo `${origin}/auth/callback`). Planned for a later slice. */}
      </div>
    </main>
  );
}

async function ErrorNote({ searchParams }: { searchParams: PageProps<"/login">["searchParams"] }) {
  const { error } = await searchParams;
  return error ? <p className="error">That sign-in link did not work or has expired. Please ask for a new one.</p> : null;
}
