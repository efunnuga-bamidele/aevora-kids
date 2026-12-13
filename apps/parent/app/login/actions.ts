"use server";
import { redirect } from "next/navigation";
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

export type CodeState = { error?: string };

/** Signs in with the 6-digit code from the sign-in email (the same email as the link). Redirects to "/" on success. */
export async function verifyCode(_prev: CodeState, form: FormData): Promise<CodeState> {
  const email = String(form.get("email") ?? "").trim().toLowerCase();
  const token = String(form.get("code") ?? "").replace(/\s+/g, "");
  if (!/^\d{6}$/.test(token)) return { error: "Enter the 6 digits from the email." };
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) || email.length > 254) return { error: "Ask for a new sign-in email, then try again." };
  const supabase = await createClient();
  const { error } = await supabase.auth.verifyOtp({ email, token, type: "email" });
  // Supabase answers otp_expired for a wrong code as well as an old one, so one message covers both.
  if (error) return { error: "That code did not work. It may be mistyped, used already or too old. Check the 6 digits, or ask for a new sign-in email." };
  redirect("/");
}
