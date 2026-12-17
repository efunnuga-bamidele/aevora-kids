"use server";
// Device secrets (command_key, hotp_secret, totp_secret) are read and used only here. What goes back to the
// browser is an enrolment code (with the Android setup QR text that carries it), a 6-digit SMS/unlock code or a
// message, never a secret.
import crypto from "node:crypto";
import { refresh } from "next/cache";
import { RedirectType, redirect } from "next/navigation";
import { requireParent } from "@/lib/dal";
import { buildPayload, byteaToBytes, signCommand } from "@/lib/commands";
import { hotp, totp } from "@/lib/rules";
import { setupQrPayload } from "@/lib/provisioning";
import { UUID_RE, enrolErrorText, isOwnerAction, parseNewDevice, reusablePendingDevice, smsBody } from "@/lib/devices";
import type { Json } from "@/lib/database.types";

/**
 * `qrPayload` is the Android setup QR text (holds the code); absent for Windows or when no valid release exists.
 * `reused`: the child already had a device of this kind waiting to be set up, so it got the new code (no second device).
 */
export type CodeState = {
  deviceId?: string; platform?: string; childName?: string; code?: string; qrPayload?: string; expiresAt?: string; reused?: boolean; error?: string;
};

/** The setup QR text for an Android code, filled in on the server for the parent who created the code. */
const qrFor = (platform: string, code: string) => (platform === "android" ? setupQrPayload(code) : undefined);

/**
 * A one-time 8-digit setup code (valid 30 minutes) for a child's new phone or laptop. If the child already has a device
 * of that kind waiting to be set up, that device gets a fresh code (the old one stops working) instead of a second
 * pending device being added.
 */
export async function addDevice(_prev: CodeState, form: FormData): Promise<CodeState> {
  const parsed = parseNewDevice(form);
  if (!parsed.ok) return { error: parsed.error };
  const { supabase } = await requireParent();
  const { childId, platform } = parsed.value;
  const [{ data: child, error: childErr }, mine] = await Promise.all([
    supabase.from("child").select("name").eq("id", childId).maybeSingle(),
    supabase.from("device").select("id, platform, owner_status, auth_user_id, created_at").eq("child_id", childId),
  ]);
  if (childErr || mine.error) return { error: enrolErrorText(childErr ?? mine.error) };
  if (!child) return { error: "This child is not in your family any more. Refresh the page and choose the child again." };

  const waiting = reusablePendingDevice(mine.data, platform);
  if (waiting) {
    const { data, error } = await supabase.rpc("renew_enrolment_code", { p_device_id: waiting });
    const row = data?.[0];
    if (row) {
      refresh();
      return { deviceId: waiting, platform, childName: child.name, code: row.code, qrPayload: await qrFor(platform, row.code), expiresAt: row.expires_at, reused: true };
    }
    // Set up or removed a moment ago: add a new device below. Any other failure is reported.
    if (!error?.message?.includes("already enrolled")) return { error: enrolErrorText(error) };
  }
  const { data, error } = await supabase.rpc("create_enrolment_code", { p_child_id: childId, p_platform: platform });
  const row = data?.[0];
  if (error || !row) return { error: enrolErrorText(error) };
  refresh();
  return { deviceId: row.device_id, platform, childName: child.name, code: row.code, qrPayload: await qrFor(platform, row.code), expiresAt: row.expires_at };
}

/** A fresh code for a device that is still waiting to be set up (replaces the old code). */
export async function renewCode(deviceId: string): Promise<CodeState> {
  if (!UUID_RE.test(deviceId)) return { error: enrolErrorText(null) };
  const { supabase } = await requireParent();
  const { data: device, error: devErr } = await supabase.from("device").select("platform, child_id").eq("id", deviceId).maybeSingle();
  if (devErr) return { error: enrolErrorText(devErr) };
  if (!device) return { error: enrolErrorText({ message: "device not found or already enrolled" }) };
  const [{ data: child }, { data, error }] = await Promise.all([
    supabase.from("child").select("name").eq("id", device.child_id).maybeSingle(),
    supabase.rpc("renew_enrolment_code", { p_device_id: deviceId }),
  ]);
  const row = data?.[0];
  if (error || !row) return { error: enrolErrorText(error) };
  return { deviceId, platform: device.platform, childName: child?.name, code: row.code, qrPayload: await qrFor(device.platform, row.code), expiresAt: row.expires_at };
}

/**
 * Whether a device shown with a setup code has been linked yet: "active" once set up, "gone" once deleted, else
 * "pending". "unknown" when the lookup failed (the caller just asks again later). Reads one row.
 */
export async function enrolStatus(deviceId: string): Promise<"pending" | "active" | "gone" | "unknown"> {
  if (!UUID_RE.test(deviceId)) return "unknown";
  const { supabase } = await requireParent();
  const { data, error } = await supabase.from("device").select("owner_status").eq("id", deviceId).maybeSingle();
  if (error) return "unknown";
  if (!data) return "gone";
  return data.owner_status === "pending" ? "pending" : "active";
}

export type CommandState = { message?: string; error?: string; seq: number };

/** Builds, signs (with the device's command_key) and queues one command. */
export async function sendCommand(prev: CommandState, form: FormData): Promise<CommandState> {
  const seq = prev.seq + 1;
  const deviceId = String(form.get("device_id") ?? "");
  if (!UUID_RE.test(deviceId)) return { error: "Could not send the command.", seq };
  const field = (k: string) => (form.has(k) ? String(form.get(k)) : undefined);
  const kind = String(form.get("kind") ?? "");
  const built = buildPayload(kind, { on: field("on"), minutes: field("minutes"), mode: field("mode"), mb: field("mb") }, new Date());
  if (!built.ok) return { error: built.error, seq };

  const { supabase } = await requireParent();
  const { data: device } = await supabase.from("device").select("owner_status, platform").eq("id", deviceId).maybeSingle();
  if (!device || !["active", "lost"].includes(device.owner_status)) return { error: "This device cannot receive commands.", seq };
  // Setup mode relaxes the accounts and USB-debugging blocks: only for an Android phone in use, never a lost one.
  if (kind === "setup_mode" && (device.platform !== "android" || device.owner_status !== "active"))
    return { error: "Setup mode is only for an Android phone in use.", seq };
  // Release hands the phone back (no limits, no longer Device Owner): only for an Android phone in use, never a lost one.
  if (kind === "release" && (device.platform !== "android" || device.owner_status !== "active"))
    return { error: "Removing Novrin is only for an Android phone in use.", seq };
  // Locate asks the phone for its position: Android only (in use or lost).
  if (kind === "locate" && device.platform !== "android") return { error: "Locate is only for an Android phone.", seq };
  const { data: secret } = await supabase.from("device_secret").select("command_key").eq("device_id", deviceId).maybeSingle();
  if (!secret) return { error: "Could not send the command.", seq };

  const cmd = { id: crypto.randomUUID(), device_id: deviceId, kind, payload: built.payload };
  const signature = signCommand(byteaToBytes(secret.command_key), cmd);
  const { error } = await supabase.from("command").insert({ ...cmd, payload: cmd.payload as Json, signature });
  if (error) return { error: "Could not send the command. Please try again.", seq };
  refresh();
  return { message: "Sent. The device will act on it when it next connects.", seq };
}

export type SmsState = { text?: string; error?: string };

/** The full SMS text to send, with the next one-time HOTP code for this device. */
export async function smsCode(_prev: SmsState, form: FormData): Promise<SmsState> {
  const deviceId = String(form.get("device_id") ?? "");
  const body = smsBody(String(form.get("choice") ?? ""), String(form.get("amount") ?? ""));
  if (!body.ok) return { error: body.error };
  if (!UUID_RE.test(deviceId)) return { error: "Could not make a code." };
  const { supabase } = await requireParent();
  const { data: counter, error } = await supabase.rpc("next_sms_counter", { p_device_id: deviceId });
  if (error || typeof counter !== "number") return { error: "Could not make a code. Please try again." };
  const { data: secret } = await supabase.from("device_secret").select("hotp_secret").eq("device_id", deviceId).maybeSingle();
  if (!secret) return { error: "Could not make a code. Please try again." };
  return { text: `NOVRIN ${body.body} ${hotp(byteaToBytes(secret.hotp_secret), counter)}` };
}

/** The current offline unlock code and when it stops being current (Unix ms). */
export async function offlineCode(deviceId: string): Promise<{ code?: string; msLeft?: number; error?: string }> {
  if (!UUID_RE.test(deviceId)) return { error: "Could not make a code." };
  const { supabase } = await requireParent();
  const { data: secret } = await supabase.from("device_secret").select("totp_secret").eq("device_id", deviceId).maybeSingle();
  if (!secret) return { error: "Could not make a code. Please try again." };
  const nowMs = Date.now();
  const now = Math.floor(nowMs / 1000);
  return { code: totp(byteaToBytes(secret.totp_secret), now), msLeft: (Math.floor(now / 30) + 1) * 30_000 - nowMs };
}

/** Marks a device lost or retired. */
export async function setOwnerStatus(deviceId: string, status: string): Promise<{ error?: string }> {
  if (!UUID_RE.test(deviceId) || !isOwnerAction(status)) return { error: "Could not change the device." };
  const { supabase } = await requireParent();
  const { data, error } = await supabase.from("device").update({ owner_status: status }).eq("id", deviceId).neq("owner_status", "retired").select("id");
  if (error || !data?.length) return { error: "Could not change the device." };
  refresh();
  return {};
}

/** Removes a device from the family (any status). Its history stays: tables pointing at it cascade or set null. */
export async function removeDevice(deviceId: string): Promise<{ error?: string }> {
  if (!UUID_RE.test(deviceId)) return { error: "Could not remove the device." };
  const { supabase } = await requireParent();
  const { data, error } = await supabase.from("device").delete().eq("id", deviceId).select("id");
  if (error || !data?.length) return { error: "Could not remove the device. It may already be gone." };
  redirect("/devices?notice=device_removed", RedirectType.replace);  // replace: Back must not reopen the gone device
}

/**
 * Deletes a device that was added but never set up (still pending). Its setup code goes with it.
 * Goes back to the Devices list, or to the child's page when `childId` is given (cancelled from there).
 */
export async function deletePendingDevice(deviceId: string, childId?: string): Promise<{ error?: string }> {
  if (!UUID_RE.test(deviceId)) return { error: "Could not cancel the setup. Refresh the page and try again." };
  const { supabase } = await requireParent();
  const { data, error } = await supabase.from("device").delete().eq("id", deviceId).eq("owner_status", "pending").select("id");
  if (error) return { error: "Could not cancel the setup. Check your internet connection and try again." };
  if (!data?.length) return { error: "Could not cancel: this device may already be set up, or gone. Refresh the page to see it." };
  // replace: Back must not reopen the gone device
  if (childId && UUID_RE.test(childId)) redirect(`/children/${childId}?notice=setup_cancelled`, RedirectType.replace);
  redirect("/devices?notice=device_removed", RedirectType.replace);
}
