import { describe, expect, it } from "vitest";
import { parseSms } from "@/lib/rules";
import { countdown, describeCommand, formatEnrolCode, locationText, mapUrl, parseNewDevice, relativeTime, smsBody, SMS_CHOICES, windowsUserName } from "@/lib/devices";

const fd = (o: Record<string, string>) => { const f = new FormData(); for (const [k, v] of Object.entries(o)) f.set(k, v); return f; };
const CHILD = "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f";

describe("parseNewDevice", () => {
  it("accepts a child and android/windows", () => {
    expect(parseNewDevice(fd({ child_id: CHILD, platform: "android" }))).toStrictEqual({ ok: true, value: { childId: CHILD, platform: "android" } });
    expect(parseNewDevice(fd({ child_id: CHILD, platform: "windows" })).ok).toBe(true);
  });
  it("refuses other platforms and bad ids", () => {
    expect(parseNewDevice(fd({ child_id: CHILD, platform: "ipad" })).ok).toBe(false);
    expect(parseNewDevice(fd({ child_id: "x", platform: "android" })).ok).toBe(false);
    expect(parseNewDevice(fd({})).ok).toBe(false);
  });
});

describe("formatting", () => {
  it("groups the enrolment code", () => expect(formatEnrolCode("12345678")).toBe("1234 5678"));
  it("counts down mm:ss and stops at expiry", () => {
    expect(countdown(30 * 60_000, 0)).toBe("30:00");
    expect(countdown(65_000, 500)).toBe("1:05");
    expect(countdown(1000, 1000)).toBeNull();
  });
  it("relative last seen", () => {
    const now = Date.parse("2027-03-10T12:00:00Z");
    expect(relativeTime(null, now)).toBe("never");
    expect(relativeTime("2027-03-10T11:59:30Z", now)).toBe("just now");
    expect(relativeTime("2027-03-10T11:55:00Z", now)).toBe("5 min ago");
    expect(relativeTime("2027-03-10T09:00:00Z", now)).toBe("3 h ago");
    expect(relativeTime("2027-03-09T11:00:00Z", now)).toBe("1 day ago");
    expect(relativeTime("2027-03-07T12:00:00Z", now)).toBe("3 days ago");
  });
  it("suggests a Windows user name", () => {
    expect(windowsUserName("Tọbi Adé")).toBe("tobi");
    expect(windowsUserName("  ")).toBe("child");
  });
  it("describes commands", () => {
    expect(describeCommand("data", { mode: "add", mb: 50 })).toBe("Add 50 MB data");
    expect(describeCommand("bedtime", { on: false })).toBe("Bedtime off");
    expect(describeCommand("setup_mode", { minutes: 60 })).toBe("Setup mode 60 min");
    expect(describeCommand("setup_mode", { minutes: 0 })).toBe("End setup mode");
    expect(describeCommand("release", { expires_at: "2027-03-10T18:00:00Z" })).toBe("Removed Novrin");
    expect(describeCommand("locate", { expires_at: "2027-03-10T18:00:00Z" })).toBe("Locate");
  });
});

describe("smsBody", () => {
  it("every choice builds an SMS the device parser accepts", () => {
    for (const c of SMS_CHOICES) {
      const r = smsBody(c, "30");
      if (!r.ok) throw new Error(r.error);
      expect(parseSms(`NOVRIN ${r.body} 123456`).result).toBe("ok");
    }
  });
  it("builds the expected words", () => {
    expect(smsBody("BONUS", "30")).toStrictEqual({ ok: true, body: "BONUS 30" });
    expect(smsBody("DATA_ADD", "50")).toStrictEqual({ ok: true, body: "DATA +50" });
    expect(smsBody("DATA_OFF", "")).toStrictEqual({ ok: true, body: "DATA OFF" });
  });
  it("checks amounts and choices", () => {
    expect(smsBody("BONUS", "241").ok).toBe(false);
    expect(smsBody("BONUS", "").ok).toBe(false);
    expect(smsBody("DATA_ADD", "2049").ok).toBe(false);
    expect(smsBody("WIPE", "").ok).toBe(false);
  });
});

describe("Locate", () => {
  const now = Date.parse("2027-03-09T18:00:00Z");
  it("says when and how close the last position is", () => {
    expect(locationText({ at: "2027-03-09T17:55:00Z", accuracy_m: 29.6 }, now)).toBe("Last seen here 5 min ago (within 30 m)");
    expect(locationText({ at: "2027-03-09T17:59:50Z", accuracy_m: null }, now)).toBe("Last seen here just now");
  });
  it("links to OpenStreetMap at the point", () => {
    expect(mapUrl(6.5244, 3.3792)).toBe("https://www.openstreetmap.org/?mlat=6.5244&mlon=3.3792#map=17/6.5244/3.3792");
  });
});
