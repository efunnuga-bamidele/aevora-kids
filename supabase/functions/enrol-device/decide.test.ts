// Run: node --experimental-strip-types --test supabase/functions/enrol-device/
import { test } from "node:test";
import assert from "node:assert/strict";
import { type CodeState, decide, deviceEmail, normaliseCode, RESUME_WINDOW_MS } from "./decide.ts";

const NOW = new Date("2026-12-17T12:00:00Z");
const at = (msFromNow: number) => new Date(NOW.getTime() + msFromNow).toISOString();
const MIN = 60_000;

/** A fresh code for a pending device, 20 minutes left. */
const fresh: CodeState = {
  expiresAt: at(20 * MIN), usedAt: null, ownerStatus: "pending", authUserId: null, lastSeen: null, lastSignInAt: null,
};
/** The same code, used a minute ago; the device was activated but has never signed in or synced. */
const resumable: CodeState = {
  ...fresh, usedAt: at(-1 * MIN), ownerStatus: "active", authUserId: "00000000-0000-0000-0000-000000000001",
};

test("no matching code", () => assert.equal(decide(null, NOW), "bad_code"));

test("fresh code for a pending device enrols", () => assert.equal(decide(fresh, NOW), "enrol"));

test("expired code", () => {
  assert.equal(decide({ ...fresh, expiresAt: at(-1) }, NOW), "bad_code");
  assert.equal(decide({ ...resumable, expiresAt: at(-1) }, NOW), "bad_code");
});

test("exactly at expiry", () => assert.equal(decide({ ...fresh, expiresAt: at(0) }, NOW), "bad_code"));

test("unreadable expiry", () => assert.equal(decide({ ...fresh, expiresAt: "not a date" }, NOW), "bad_code"));

test("fresh code for a device that is not pending or already has a user", () => {
  assert.equal(decide({ ...fresh, ownerStatus: "active" }, NOW), "bad_code");
  assert.equal(decide({ ...fresh, authUserId: "u" }, NOW), "bad_code");
});

test("used code while the first request is still running: in progress, retried", () => {
  assert.equal(decide({ ...fresh, usedAt: at(-2000) }, NOW), "in_progress");
});

test("used code, device still pending, after the window", () => {
  assert.equal(decide({ ...fresh, usedAt: at(-RESUME_WINDOW_MS - 1) }, NOW), "bad_code");
});

test("resume ok: lost reply, same code within the window", () => {
  assert.equal(decide(resumable, NOW), "resume");
  assert.equal(decide({ ...resumable, usedAt: at(-RESUME_WINDOW_MS) }, NOW), "resume");
});

test("resume after the window", () => {
  assert.equal(decide({ ...resumable, usedAt: at(-RESUME_WINDOW_MS - 1) }, NOW), "bad_code");
  assert.equal(decide({ ...resumable, usedAt: at(-25 * MIN) }, NOW), "bad_code");
});

test("resume after expiry", () => {
  assert.equal(decide({ ...resumable, usedAt: at(-30 * 1000), expiresAt: at(-1000) }, NOW), "bad_code");
});

test("unreadable used_at", () => assert.equal(decide({ ...resumable, usedAt: "garbage" }, NOW), "bad_code"));

test("synced device (last_seen set) is never resumed", () => {
  assert.equal(decide({ ...resumable, lastSeen: at(-10_000) }, NOW), "bad_code");
});

test("signed-in device (last_sign_in_at set) is never resumed", () => {
  assert.equal(decide({ ...resumable, lastSignInAt: at(-10_000) }, NOW), "bad_code");
});

test("retired device", () => assert.equal(decide({ ...resumable, ownerStatus: "retired" }, NOW), "bad_code"));

test("lost device", () => assert.equal(decide({ ...resumable, ownerStatus: "lost" }, NOW), "bad_code"));

test("active device with no auth user", () => {
  assert.equal(decide({ ...resumable, authUserId: null }, NOW), "bad_code");
});

test("normaliseCode ignores spaces and dashes, needs exactly 8 digits", () => {
  assert.equal(normaliseCode("1234 5678"), "12345678");
  assert.equal(normaliseCode(" 12-34 56-78 "), "12345678");
  for (const bad of ["1234", "123456789", "1234_5678", "1234567a", "", 12345678, null, undefined]) {
    assert.equal(normaliseCode(bad), null, String(bad));
  }
});

test("deviceEmail is unique per random value and keeps the device id and invalid domain", () => {
  const id = "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f";
  assert.equal(deviceEmail(id, new Uint8Array([0, 15, 160, 255])), `device-${id}.000fa0ff@devices.novrin.invalid`);
  assert.notEqual(deviceEmail(id, new Uint8Array([1, 2, 3, 4])), deviceEmail(id, new Uint8Array([1, 2, 3, 5])));
});
