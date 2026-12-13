import { Suspense } from "react";
import { BrandMark } from "@/components/icons";
import { LoginForm } from "./LoginForm";

export default function LoginPage({ searchParams }: PageProps<"/login">) {
  return (
    <main className="auth">
      <div className="auth-head">
        <BrandMark size={64} />
        <h1>Aevora Parent</h1>
        <p className="muted">Look after your children&apos;s learning and devices.</p>
      </div>
      <div className="card auth-card">
        <Suspense fallback={null}><ErrorNote searchParams={searchParams} /></Suspense>
        <LoginForm />
        {/* GOOGLE SIGN-IN: add a "Continue with Google" button here (supabase.auth.signInWithOAuth,
            provider "google", redirectTo `${origin}/auth/callback`). Planned for a later slice. */}
      </div>
      <p className="auth-foot muted">No password needed. We email you a link and a 6&#8209;digit code.</p>
    </main>
  );
}

async function ErrorNote({ searchParams }: { searchParams: PageProps<"/login">["searchParams"] }) {
  const { error } = await searchParams;
  return error ? <p className="notice danger" role="alert">That sign-in link did not work or has expired. Please ask for a new one.</p> : null;
}
