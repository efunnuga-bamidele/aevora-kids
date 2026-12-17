// Short status messages shown after a server action redirects back with ?notice=<code>. Tested in tests/notices.test.ts.

const NOTICES: Record<string, { text: string; error?: boolean }> = {
  approved: { text: "Approved." },
  approved_nothing_to_send: { text: "Approved, but there was nothing to send to the phone." },
  approved_offline: { text: "Approved — devices will be updated when connected." },
  approved_no_phone: { text: "Approved, but your child has no phone set up with Novrin to send it to." },
  send_failed: { text: "Could not send the approval to the devices, so the request is still waiting. Please try again.", error: true },
  denied: { text: "Denied." },
  already: { text: "That request was already decided." },
  saved: { text: "Saved." },
  saved_offline: { text: "Saved. Devices will pick up the change at their next check-in." },
  removed: { text: "Removed." },
  removed_offline: { text: "Removed. Devices will pick up the change at their next check-in." },
  device_removed: { text: "Device removed from the family." },
  setup_cancelled: { text: "Setup cancelled. That setup code no longer works." },
  duplicate: { text: "That number is already on the list.", error: true },
  error: { text: "Something went wrong. Nothing was changed; please try again.", error: true },
};

/** The message for a notice code, or null for a missing or unknown code. */
export function noticeFor(code: string | string[] | undefined): { text: string; error: boolean } | null {
  const n = typeof code === "string" && Object.hasOwn(NOTICES, code) ? NOTICES[code] : undefined;
  return n ? { text: n.text, error: !!n.error } : null;
}

/** The code to redirect with after a change: plain, or "_offline" when the devices could not be told yet. */
export const changed = (base: "approved" | "saved" | "removed", devicesOk: boolean) => (devicesOk ? base : `${base}_offline`);
