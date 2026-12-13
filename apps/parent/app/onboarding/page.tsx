import { Suspense } from "react";
import { redirect } from "next/navigation";
import { requireUser } from "@/lib/dal";
import { BrandMark } from "@/components/icons";
import { OnboardingForm } from "./OnboardingForm";

export default function OnboardingPage() {
  return (
    <main className="auth">
      <div className="auth-head">
        <BrandMark size={64} />
        <h1>Welcome to Novrin Parent</h1>
        <p className="muted">Let&apos;s get your family set up.</p>
      </div>
      <div className="card auth-card">
        <ol className="steps">
          <li aria-current="step">Set up your family</li>
          <li>Add your children</li>
          <li>Add their phones and laptops</li>
        </ol>
        <Suspense fallback={<p className="muted">Loading…</p>}>
          <Onboarding />
        </Suspense>
      </div>
    </main>
  );
}

async function Onboarding() {
  const { supabase, user } = await requireUser();
  const { data: parent } = await supabase.from("parent").select("id").eq("auth_user_id", user.id).maybeSingle();
  if (parent) redirect("/");
  return (
    <>
      <p>First, set up your family. You can add your children next.</p>
      <OnboardingForm />
    </>
  );
}
