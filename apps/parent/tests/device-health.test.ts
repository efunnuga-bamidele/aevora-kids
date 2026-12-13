import { describe, expect, it } from "vitest";
import { deviceHealth } from "@/lib/devices";

const NOW = Date.parse("2026-12-13T12:00:00Z");
const ago = (h: number) => new Date(NOW - h * 3600_000).toISOString();

describe("deviceHealth", () => {
  it("is ok for an active device seen in the last day", () => {
    expect(deviceHealth({ owner_status: "active", last_seen: ago(0.1) }, NOW)).toEqual({ tone: "ok", label: "Active" });
    expect(deviceHealth({ owner_status: "active", last_seen: ago(23) }, NOW).tone).toBe("ok");
  });

  it("warns when an active device has not been seen for a day or more, or never", () => {
    expect(deviceHealth({ owner_status: "active", last_seen: ago(25) }, NOW)).toEqual({ tone: "warn", label: "Not seen recently" });
    expect(deviceHealth({ owner_status: "active", last_seen: null }, NOW)).toEqual({ tone: "warn", label: "Not connected yet" });
  });

  it("shows set-up, lost and retired devices by their status", () => {
    expect(deviceHealth({ owner_status: "pending", last_seen: null }, NOW)).toEqual({ tone: "warn", label: "Waiting to be set up" });
    expect(deviceHealth({ owner_status: "lost", last_seen: ago(1) }, NOW)).toEqual({ tone: "danger", label: "Lost" });
    expect(deviceHealth({ owner_status: "retired", last_seen: ago(1) }, NOW)).toEqual({ tone: "muted", label: "Retired" });
  });
});

describe("deviceHealth for a phone Novrin was removed from", () => {
  it("shows Removed instead of Active once the release command is done", () => {
    expect(deviceHealth({ owner_status: "active", last_seen: ago(0.1), released: true }, NOW)).toEqual({ tone: "muted", label: "Removed" });
    expect(deviceHealth({ owner_status: "lost", last_seen: ago(0.1), released: true }, NOW).label).toBe("Removed");
  });

  it("still shows Retired for a retired device", () => {
    expect(deviceHealth({ owner_status: "retired", last_seen: null, released: true }, NOW).label).toBe("Retired");
  });
});
