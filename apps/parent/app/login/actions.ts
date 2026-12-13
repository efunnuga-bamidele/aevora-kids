"use server";
import { createClient } from "@/lib/supabase/server";

export type LoginState = { sent?: string; error?: string };

export async function sendMagicLink(_prev: LoginState, form: FormData): Promise<LoginState> {
  const email = String(form.get("email") ?? "").trim().toLowerCase();
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) || email.length > 254) return { error: "Enter a valid email address." };
  const siteUrl = process.env.SITE_URL?.replace(/\/+$/, "");
  if (!siteUrl) return { error: "Sign-in is not configured." };
  const supabase = await createClient();
  const { error } = await supabase.auth.signInWithOtp({ email, options: { emailRedirectTo: `${siteUrl}/auth/callback` } });
  if (error?.code === "over_email_send_rate_limit") {
    return { error: "Too many sign-in emails were sent this hour. Please wait up to an hour, then try again. If you already have a link from the last hour, you can use that one." };
  }
  if (error) return { error: "We could not send the link. Please try again in a minute." };
  return { sent: email };
}
