// Edge function: enrol a child's device with a one-time code. See docs/specs/DEVICE_SYNC.md section 1.
// Deployed with verify_jwt = false: the device has no session yet; the publishable key is enough to reach it.
// Runs with the service role (bypasses RLS), so every check below matters.
import { createClient } from "npm:@supabase/supabase-js@2";
import { decide, normaliseCode } from "./decide.ts";

const MAX_FAILS = 20;            // failed attempts, all callers together
const FAIL_WINDOW_MIN = 10;

const admin = createClient(
  Deno.env.get("SUPABASE_URL")!,
  Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!,
  { auth: { persistSession: false, autoRefreshToken: false } },
);

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });
}

const toHex = (b: Uint8Array) => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
// PostgREST returns bytea as "\x<hex>".
const byteaHex = (v: string) => (v.startsWith("\\x") ? v.slice(2) : v).toLowerCase();

async function sha256Hex(s: string): Promise<string> {
  return toHex(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s))));
}

function randomPassword(): string {
  const b = crypto.getRandomValues(new Uint8Array(32));
  return btoa(String.fromCharCode(...b)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function recordFail() {
  await admin.from("enrol_attempt").insert({});
}

Deno.serve(async (req) => {
  if (req.method !== "POST") return json(405, { error: "method" });

  let body: { code?: unknown; platform?: unknown; model?: unknown };
  try { body = await req.json(); } catch { return json(400, { error: "bad_request" }); }

  const code = normaliseCode(body.code);
  const platform = body.platform;
  const model = typeof body.model === "string" ? body.model.slice(0, 100) : null;
  if (code === null || (platform !== "android" && platform !== "windows")) {
    return json(400, { error: "bad_request" });
  }

  // Throttle: too many failures recently (all callers) -> refuse before looking at the code.
  const since = new Date(Date.now() - FAIL_WINDOW_MIN * 60_000).toISOString();
  const { count, error: cErr } = await admin.from("enrol_attempt")
    .select("id", { count: "exact", head: true }).gt("at", since);
  if (cErr) return json(500, { error: "server" });
  if ((count ?? 0) >= MAX_FAILS) return json(429, { error: "try_later" });

  // Read everything first. Nothing is changed until every read that can fail has succeeded, so a server error
  // never spends the code or leaves a device active without its secrets having been read.
  const { data: row, error: rErr } = await admin.from("device_enrolment")
    .select("device_id, expires_at, used_at")
    .eq("code_hash", "\\x" + (await sha256Hex(code)))
    .eq("platform", platform)
    .maybeSingle();
  if (rErr) return json(500, { error: "server" });

  let dev: { id: string; child_id: string; owner_status: string; auth_user_id: string | null; last_seen: string | null; child: unknown } | null = null;
  if (row) {
    const { data, error } = await admin.from("device")
      .select("id, child_id, owner_status, auth_user_id, last_seen, child:child_id(family_id)")
      .eq("id", row.device_id).maybeSingle();
    if (error) return json(500, { error: "server" });
    dev = data;
  }
  const decision = decide(row && dev ? {
    expiresAt: row.expires_at, usedAt: row.used_at, ownerStatus: dev.owner_status,
    authUserId: dev.auth_user_id, lastSeen: dev.last_seen,
  } : null, new Date());
  if (decision === "bad_code" || !row || !dev) { await recordFail(); return json(400, { error: "bad_code" }); }
  const deviceId: string = row.device_id;

  const familyId = (dev.child as { family_id: string }).family_id;
  const [{ data: sec, error: sErr }, { data: nums, error: nErr }] = await Promise.all([
    admin.from("device_secret").select("hotp_secret, totp_secret, command_key").eq("device_id", deviceId).single(),
    admin.from("parent_number").select("phone").eq("family_id", familyId).eq("can_send_sms_commands", true),
  ]);
  if (sErr || !sec || nErr) return json(500, { error: "server" });

  const email = `device-${deviceId}@devices.novrin.invalid`;
  const password = randomPassword();

  if (decision === "enrol") {
    // Claim the code atomically: only one caller can flip used_at from null.
    const nowIso = new Date().toISOString();
    const { data: claimed, error: uErr } = await admin.from("device_enrolment")
      .update({ used_at: nowIso })
      .eq("device_id", deviceId)
      .is("used_at", null)
      .gt("expires_at", nowIso)
      .select("device_id");
    if (uErr) return json(500, { error: "server" });
    if (!claimed || claimed.length !== 1) { await recordFail(); return json(400, { error: "bad_code" }); }

    const release = () => admin.from("device_enrolment").update({ used_at: null }).eq("device_id", deviceId);

    const { data: created, error: aErr } = await admin.auth.admin.createUser({
      email, password, email_confirm: true, app_metadata: { novrin_device: deviceId },
    });
    if (aErr || !created.user) { await release(); return json(500, { error: "server" }); }

    const { data: activated, error: upErr } = await admin.from("device")
      .update({ auth_user_id: created.user.id, model, owner_status: "active" })
      .eq("id", deviceId).eq("owner_status", "pending")
      .select("id");
    if (upErr || !activated || activated.length !== 1) {
      await admin.auth.admin.deleteUser(created.user.id);
      await release();
      return json(500, { error: "server" });
    }
  } else {
    // "resume": the first reply was lost. The device has never synced (decide() checked last_seen), so the only
    // copy of the old password is gone with that reply: give the same auth user a fresh one.
    const { error: pErr } = await admin.auth.admin.updateUserById(dev.auth_user_id!, { password });
    if (pErr) return json(500, { error: "server" });
  }

  return json(200, {
    device_id: deviceId,
    child_id: dev.child_id,
    email,
    password,
    hotp_secret_hex: byteaHex(sec.hotp_secret),
    totp_secret_hex: byteaHex(sec.totp_secret),
    command_key_hex: byteaHex(sec.command_key),
    parent_numbers: (nums ?? []).map((n) => n.phone),
    time_zone: "Africa/Lagos",
  });
});
