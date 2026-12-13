// Validation for parent phone numbers (SHARED_RULES 1.3). Tested in tests/parent-numbers.test.ts.
// Server only, because lib/rules.ts is (it uses node:crypto).
import "server-only";
import { normalisePhone } from "@/lib/rules";

export const PARENT_PHONE_RE = /^\+\d{8,15}$/;

export type PhoneResult = { ok: true; phone: string } | { ok: false; error: string };

/** Normalises a parent number to E.164 Nigerian form, then checks it: no letters, and `+` then 8 to 15 digits. */
export function parseParentPhone(raw: string): PhoneResult {
  const error = "Enter a phone number, e.g. 0803 123 4567 or +234 803 123 4567.";
  if (/\p{L}/u.test(raw)) return { ok: false, error };
  const phone = normalisePhone(raw.trim());
  return PARENT_PHONE_RE.test(phone) ? { ok: true, phone } : { ok: false, error };
}
