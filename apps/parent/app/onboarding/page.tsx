import { Suspense } from "react";
import { redirect } from "next/navigation";
import { requireUser } from "@/lib/dal";
import { OnboardingForm } from "./OnboardingForm";

export default function OnboardingPage() {
  return (
    <main>
      <h1>Welcome to Aevora Parent</h1>
      <Suspense fallback={<p className="muted">Loading…</p>}>
        <Onboarding />
      </Suspense>
    </main>
  );
}

async function Onboarding() {
  const { supabase, user } = await requireUser();
  const { data: parent } = await supabase.from("parent").select("id").eq("auth_user_id", user.id).maybeSingle();
  if (parent) redirect("/");
  return (
    <div className="card">
      <p>First, set up your family. You can add your children next.</p>
      <OnboardingForm />
    </div>
  );
}
