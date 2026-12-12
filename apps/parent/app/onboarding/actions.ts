"use server";
import { redirect } from "next/navigation";
import { requireUser } from "@/lib/dal";

export type OnboardingState = { errors?: Record<string, string> };

export async function createFamily(_prev: OnboardingState, form: FormData): Promise<OnboardingState> {
  const familyName = String(form.get("family_name") ?? "").trim();
  const parentName = String(form.get("parent_name") ?? "").trim();
  const errors: Record<string, string> = {};
  if (familyName.length < 1 || familyName.length > 60) errors.family_name = "Enter a family name (up to 60 letters).";
  if (parentName.length < 1 || parentName.length > 60) errors.parent_name = "Enter your name (up to 60 letters).";
  if (Object.keys(errors).length) return { errors };

  const { supabase } = await requireUser();
  const { error } = await supabase.rpc("create_family", { family_name: familyName, parent_name: parentName });
  if (error && !error.message.includes("already a parent")) return { errors: { form: "We could not create your family. Please try again." } };
  redirect("/");
}
