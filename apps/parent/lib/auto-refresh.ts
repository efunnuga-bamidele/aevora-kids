/** How often a device page re-reads its data: every 4 s while a command waits, else every 30 s. */
export function refreshDelayMs(waiting: boolean): number {
  return waiting ? 4_000 : 30_000;
}

/** A command still on its way to the device (not yet done or failed). */
export function isWaiting(status: string): boolean {
  return status === "queued" || status === "delivered";
}
