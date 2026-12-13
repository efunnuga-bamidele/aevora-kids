import { describe, expect, it } from "vitest";
import { protectionNote } from "@/lib/devices";

describe("protectionNote", () => {
  it("says a protected device is protected", () => {
    expect(protectionNote({ owner_status: "active", protected: true })).toEqual({ ok: true, text: expect.stringMatching(/^Protected/) });
  });

  it("warns that an unprotected device needs the factory reset setup", () => {
    const note = protectionNote({ owner_status: "active", protected: false });
    expect(note?.ok).toBe(false);
    expect(note?.text).toMatch(/factory reset/);
  });

  it("says nothing when the device has not reported, or is retired or pending", () => {
    expect(protectionNote({ owner_status: "active", protected: null })).toBeNull();
    expect(protectionNote({ owner_status: "retired", protected: false })).toBeNull();
    expect(protectionNote({ owner_status: "pending", protected: false })).toBeNull();
  });

  it("still warns for a device marked lost", () => {
    expect(protectionNote({ owner_status: "lost", protected: false })?.ok).toBe(false);
  });
});

describe("protectionNote after Novrin was removed", () => {
  it("no longer says Protected", () => {
    expect(protectionNote({ owner_status: "active", protected: true, released: true })).toBeNull();
  });
});
