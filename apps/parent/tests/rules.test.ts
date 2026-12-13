// Loads every case in shared/test-vectors/*.json and checks lib/rules.ts against it.
import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import * as R from "@/lib/rules";

const dir = path.resolve(__dirname, "../../../shared/test-vectors");
// eslint-disable-next-line @typescript-eslint/no-explicit-any
const load = (f: string): any => JSON.parse(fs.readFileSync(path.join(dir, f), "utf8"));

const c = load("codes.json");
const key = Buffer.from(c.secret_ascii, "ascii");
const r = load("rewards.json");
const d = load("data.json");

type V = Record<string, unknown>;
const cases = (arr: V[], name: (v: V) => string) => arr.map((v) => [name(v), v] as [string, V]);

describe("codes.json", () => {
  it.each(cases(c.hotp, (v) => `hotp ${v.counter}`))("%s", (_, v) => expect(R.hotp(key, v.counter as number)).toBe(v.code));
  it.each(cases(c.totp, (v) => `totp ${v.unix_seconds}`))("%s", (_, v) => expect(R.totp(key, v.unix_seconds as number)).toBe(v.code));
  it.each(cases(c.hotp_accept, (v) => `hotp_accept ${v.why}`))("%s", (_, v) =>
    expect(R.acceptHotp(key, v.last_used as number, v.code as string)).toBe(v.accepted_counter));
  it.each(cases(c.totp_accept, (v) => `totp_accept ${v.why}`))("%s", (_, v) =>
    expect(R.acceptTotp(key, v.unix_seconds as number, v.code as string)).toBe(v.accepted));
  it.each(cases(c.parse_sms, (v) => `parse "${v.text}"`))("%s", (_, v) => expect(R.parseSms(v.text as string)).toStrictEqual(v.expect));
  it.each(cases(c.normalise_phone, (v) => `phone ${v.raw}`))("%s", (_, v) => expect(R.normalisePhone(v.raw as string)).toBe(v.expect));
});

describe("rewards.json", () => {
  it.each(cases(r.earned_minutes, (v) => `earned ${JSON.stringify(v)}`))("%s", (_, v) =>
    expect(R.earnedMinutes(v.active_minutes as number, v.quiz_score as number | null, v.earn_rate as number)).toBe(v.expect));
  it.each(cases(r.spend_allowed, (v) => `spend ${JSON.stringify(v)}`))("%s", (_, v) =>
    expect(R.spendAllowed(v.used_today as number, v.daily_cap as number, v.requested as number, v.balance as number, v.bedtime as boolean)).toBe(v.expect));
  it.each(cases(r.rollover_expired, (v) => `rollover ${v.balance}`))("%s", (_, v) =>
    expect(R.rolloverExpired(v.balance as number, v.rollover_cap as number)).toBe(v.expect));
});

describe("data.json", () => {
  it.each(cases(d.cases, (v) => `data: ${v.name}`))("%s", (_, v) =>
    expect(R.decideData({ ...(v as unknown as R.DataInput), rules: d.rules })).toStrictEqual(v.expect));
});

describe("vector count", () => {
  it("covers all 68 shared vectors", () => {
    const n = ["hotp", "totp", "hotp_accept", "totp_accept", "parse_sms", "normalise_phone"].reduce((a, k) => a + c[k].length, 0)
      + ["earned_minutes", "spend_allowed", "rollover_expired"].reduce((a, k) => a + r[k].length, 0) + d.cases.length;
    expect(n).toBe(68);
  });
});
