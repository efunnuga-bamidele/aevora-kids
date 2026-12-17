import { describe, expect, it } from "vitest";
import { commandSentence, commandStatus, deviceNoun, historyHref, mediaLabel, parseBefore, smsStatus, textPreview } from "@/lib/history";

const NOW = Date.parse("2026-12-17T12:00:00Z");

describe("commandSentence", () => {
  it("names the device the way a parent would", () => {
    expect(commandSentence("lock", {}, "android")).toBe("Locked the phone");
    expect(commandSentence("unlock", {}, "windows")).toBe("Unlocked the laptop");
    expect(commandSentence("lock", {}, undefined)).toBe("Locked the device");
    expect(deviceNoun("ipad")).toBe("iPad");
  });

  it("puts the amounts from the payload into words", () => {
    expect(commandSentence("bonus", { minutes: 30, expires_at: "x" })).toBe("Added 30 fun minutes");
    expect(commandSentence("bonus", { minutes: 1 })).toBe("Added 1 fun minute");
    expect(commandSentence("data", { mode: "off" })).toBe("Turned mobile data off");
    expect(commandSentence("data", { mode: "on" })).toBe("Turned mobile data on");
    expect(commandSentence("data", { mode: "add", mb: 50 })).toBe("Added 50 MB of mobile data");
    expect(commandSentence("bedtime", { on: true })).toBe("Turned bedtime on");
    expect(commandSentence("bedtime", { on: false })).toBe("Turned bedtime off");
    expect(commandSentence("setup_mode", { minutes: 0 })).toBe("Ended setup mode");
    expect(commandSentence("setup_mode", { minutes: 60 })).toBe("Turned on setup mode for 60 minutes");
  });

  it("covers every kind the database allows", () => {
    expect(commandSentence("apply_rules", {}, "android")).toBe("Sent the latest rules to the phone");
    expect(commandSentence("status", {}, "android")).toBe("Asked the phone for an update");
    expect(commandSentence("release", {}, "android")).toBe("Removed Novrin from the phone");
    expect(commandSentence("locate", {}, "android")).toBe("Asked where the phone is");
    expect(commandSentence("approve_install", {})).toBe("Allowed an app to be installed");
  });

  it("never shows raw data for an odd payload or kind", () => {
    expect(commandSentence("bonus", null)).toBe("Added fun minutes");
    expect(commandSentence("bonus", { minutes: "30; drop" })).toBe("Added fun minutes");
    expect(commandSentence("data", ["add"])).toBe("Added mobile data");
    expect(commandSentence("bedtime", {})).toBe("Changed bedtime");
    expect(commandSentence("something_new", {}, "windows")).toBe("Sent an instruction to the laptop");
  });
});

describe("commandStatus", () => {
  const later = { expires_at: "2026-12-18T11:00:00Z" };
  it("says what each status means in plain words", () => {
    expect(commandStatus("queued", later, NOW)).toEqual({ label: "Waiting for the device to come online", tone: "warn" });
    expect(commandStatus("delivered", later, NOW)).toEqual({ label: "The device got it", tone: "ok" });
    expect(commandStatus("done", later, NOW)).toEqual({ label: "Done", tone: "ok" });
    expect(commandStatus("failed", later, NOW)).toEqual({ label: "The device could not do it", tone: "danger" });
    expect(commandStatus("weird", later, NOW).label).toBe("Unknown");
  });

  it("says a waiting command is too late once it has expired", () => {
    expect(commandStatus("queued", { expires_at: "2026-12-17T11:59:59Z" }, NOW).label).toBe("Too late: the device was offline for a day");
    expect(commandStatus("queued", {}, NOW).label).toBe("Waiting for the device to come online");
    expect(commandStatus("done", { expires_at: "2026-12-01T00:00:00Z" }, NOW).label).toBe("Done");
  });
});

describe("smsStatus and mediaLabel", () => {
  it("labels SMS commands by whether the code was right", () => {
    expect(smsStatus(true)).toEqual({ label: "Code accepted", tone: "ok" });
    expect(smsStatus(false)).toEqual({ label: "Wrong code, ignored", tone: "danger" });
  });

  it("names each media kind, and nothing when there is none", () => {
    expect(mediaLabel("photo")).toBe("Photo");
    expect(mediaLabel("voice")).toBe("Voice note");
    expect(mediaLabel("video")).toBe("Video");
    expect(mediaLabel("document")).toBe("Document");
    expect(mediaLabel("other")).toBe("Attachment");
    expect(mediaLabel(null)).toBeNull();
  });
});

describe("textPreview", () => {
  it("leaves short text alone", () => {
    expect(textPreview("See you at six")).toBeNull();
    expect(textPreview("a".repeat(280))).toBeNull();
  });

  it("cuts long text at a word", () => {
    const text = "word ".repeat(100);
    const p = textPreview(text, 20);
    expect(p).toBe("word word word word…");
    expect(textPreview("x".repeat(30), 20)).toBe(`${"x".repeat(20)}…`);
  });
});

describe("parseBefore and historyHref", () => {
  it("accepts only timestamps", () => {
    expect(parseBefore("2026-12-17T10:00:00.123456+00:00")).toBe("2026-12-17T10:00:00.123456+00:00");
    expect(parseBefore(["2026-12-17T10:00:00Z", "x"])).toBe("2026-12-17T10:00:00Z");
    expect(parseBefore("yesterday")).toBeNull();
    expect(parseBefore("2026-12-17T10:00:00Z,created_at.gt.2000")).toBeNull();
    expect(parseBefore(undefined)).toBeNull();
  });

  it("builds links with the filter and page", () => {
    expect(historyHref("/commands", null, null)).toBe("/commands");
    expect(historyHref("/messages", "c1", null)).toBe("/messages?child=c1");
    expect(historyHref("/commands", "c1", "2026-12-17T10:00:00+00:00")).toBe("/commands?child=c1&before=2026-12-17T10%3A00%3A00%2B00%3A00");
  });
});
