// Checks lib/commands.ts against every `sign` case in shared/test-vectors/commands.json, plus payload building.
import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { buildPayload, byteaToBytes, canonicalPayload, formatExpiry, signCommand, type Command } from "@/lib/commands";

const file = path.resolve(__dirname, "../../../shared/test-vectors/commands.json");
const vectors = JSON.parse(fs.readFileSync(file, "utf8")) as {
  command_key_hex: string;
  sign: { command: Command; canonical_payload: string; signature: string }[];
};
const key = Uint8Array.from(Buffer.from(vectors.command_key_hex, "hex"));

describe("commands.json sign cases", () => {
  it("has sign cases", () => expect(vectors.sign.length).toBeGreaterThan(0));
  it.each(vectors.sign.map((v) => [`${v.command.kind} ${v.command.id}`, v] as const))("%s", (_, v) => {
    expect(canonicalPayload(v.command.payload)).toBe(v.canonical_payload);
    expect(signCommand(key, v.command)).toBe(v.signature);
  });
});

describe("canonicalPayload", () => {
  it("rejects non-integer numbers and nested values", () => {
    expect(() => canonicalPayload({ minutes: 1.5 })).toThrow(TypeError);
    // @ts-expect-error nested objects are not allowed
    expect(() => canonicalPayload({ x: { y: 1 } })).toThrow(TypeError);
  });
});

describe("buildPayload", () => {
  const now = new Date("2027-03-09T18:00:00.123Z");
  const exp = "2027-03-10T18:00:00Z";
  const ok = (kind: string, input: Record<string, string> = {}) => {
    const r = buildPayload(kind, input, now);
    if (!r.ok) throw new Error(r.error);
    return r.payload;
  };
  const bad = (kind: string, input: Record<string, string> = {}) => expect(buildPayload(kind, input, now).ok).toBe(false);

  it("expires 24 h later without milliseconds", () => expect(formatExpiry(new Date("2027-01-02T03:04:05.678Z"))).toBe("2027-01-02T03:04:05Z"));
  it.each(["lock", "unlock", "apply_rules", "status"])("%s has only expires_at", (k) => expect(ok(k, { minutes: "5" })).toStrictEqual({ expires_at: exp }));
  it("bedtime on/off is a boolean", () => {
    expect(ok("bedtime", { on: "true" })).toStrictEqual({ on: true, expires_at: exp });
    expect(ok("bedtime", { on: "false" })).toStrictEqual({ on: false, expires_at: exp });
    bad("bedtime", { on: "yes" });
    bad("bedtime");
  });
  it("bonus is 1-240 whole minutes", () => {
    expect(ok("bonus", { minutes: "30" })).toStrictEqual({ minutes: 30, expires_at: exp });
    expect(ok("bonus", { minutes: "1" }).minutes).toBe(1);
    expect(ok("bonus", { minutes: "240" }).minutes).toBe(240);
    for (const m of ["0", "241", "1.5", "-5", "", "abc"]) bad("bonus", { minutes: m });
  });
  it("setup_mode is 0-240 whole minutes, 0 ending it", () => {
    expect(ok("setup_mode", { minutes: "60" })).toStrictEqual({ minutes: 60, expires_at: exp });
    expect(ok("setup_mode", { minutes: "0" })).toStrictEqual({ minutes: 0, expires_at: exp });
    expect(ok("setup_mode", { minutes: "240" }).minutes).toBe(240);
    for (const m of ["241", "-1", "1.5", "", "abc"]) bad("setup_mode", { minutes: m });
    bad("setup_mode");
  });
  it("data on/off carries no mb; add needs 1-2048 mb", () => {
    expect(ok("data", { mode: "on", mb: "50" })).toStrictEqual({ mode: "on", expires_at: exp });
    expect(ok("data", { mode: "off" })).toStrictEqual({ mode: "off", expires_at: exp });
    expect(ok("data", { mode: "add", mb: "50" })).toStrictEqual({ mode: "add", mb: 50, expires_at: exp });
    expect(ok("data", { mode: "add", mb: "2048" }).mb).toBe(2048);
    for (const mb of ["0", "2049", "", "1e3"]) bad("data", { mode: "add", mb });
    bad("data", { mode: "more" });
  });
  it("refuses unknown kinds", () => {
    bad("wipe");
  });
  it("approve_install needs an app name and 1-240 minutes; a package must be an Android package name", () => {
    expect(ok("approve_install", { app_name: "Duolingo", minutes: "60" })).toStrictEqual({ app_name: "Duolingo", minutes: 60, expires_at: exp });
    expect(ok("approve_install", { app_name: "Duolingo", minutes: "60", package: "com.duolingo" }))
      .toStrictEqual({ app_name: "Duolingo", minutes: 60, package: "com.duolingo", expires_at: exp });
    expect(ok("approve_install", { app_name: "a".repeat(100), minutes: "240" }).minutes).toBe(240);
    bad("approve_install");
    for (const app_name of ["", "  ", "a".repeat(101), "Duo\nlingo", "Duo\u007f"]) bad("approve_install", { app_name, minutes: "60" });
    for (const minutes of ["0", "241", "1.5", ""]) bad("approve_install", { app_name: "Duolingo", minutes });
    for (const pkg of ["duolingo", "", "1com.x", "com.x-y", "a." + "b".repeat(254)]) bad("approve_install", { app_name: "Duolingo", minutes: "60", package: pkg });
  });
  it("a built payload signs and matches the canonical form", () => {
    const cmd = { id: "0b9a6f62-1111-4a2b-8c3d-000000000002", device_id: "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", kind: "bonus",
      payload: buildPayload("bonus", { minutes: "30" }, new Date("2027-03-09T18:00:00Z")) };
    if (!cmd.payload.ok) throw new Error("bad");
    expect(signCommand(key, { ...cmd, payload: cmd.payload.payload })).toBe(vectors.sign[1].signature);
  });
});

describe("setup_mode payload", () => {
  it("built for 60 minutes, signs to the shared vector", () => {
    const v = vectors.sign.find((s) => s.command.id === "0b9a6f62-1111-4a2b-8c3d-000000000017")!;
    const built = buildPayload("setup_mode", { minutes: "60" }, new Date("2027-03-09T18:00:00Z"));
    if (!built.ok) throw new Error(built.error);
    expect(signCommand(key, { ...v.command, payload: built.payload })).toBe(v.signature);
  });
});

describe("release payload", () => {
  it("is only expires_at, whatever fields come in, and signs to the shared vector", () => {
    const v = vectors.sign.find((s) => s.command.id === "0b9a6f62-1111-4a2b-8c3d-000000000026")!;
    const built = buildPayload("release", { minutes: "5", on: "true", mode: "on", mb: "50" }, new Date("2027-03-09T18:00:00Z"));
    if (!built.ok) throw new Error(built.error);
    expect(built.payload).toStrictEqual({ expires_at: "2027-03-10T18:00:00Z" });
    expect(signCommand(key, { ...v.command, payload: built.payload })).toBe(v.signature);
  });
});

describe("approve_install payload", () => {
  it("built for Duolingo, signs to the shared vector", () => {
    const v = vectors.sign.find((s) => s.command.kind === "approve_install")!;
    const built = buildPayload("approve_install", { app_name: "Duolingo", minutes: "60", package: "com.duolingo" }, new Date("2027-03-09T18:00:00Z"));
    if (!built.ok) throw new Error(built.error);
    expect(built.payload).toStrictEqual(v.command.payload);
    expect(signCommand(key, { ...v.command, payload: built.payload })).toBe(v.signature);
  });
});

describe("byteaToBytes", () => {
  it("decodes PostgREST \\x hex", () => expect([...byteaToBytes("\\x00ff10")]).toStrictEqual([0, 255, 16]));
  it("rejects anything else", () => {
    expect(() => byteaToBytes("00ff")).toThrow();
    expect(() => byteaToBytes("\\x0")).toThrow();
  });
});
