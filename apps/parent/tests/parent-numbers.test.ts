import { describe, expect, it } from "vitest";
import { parseParentPhone } from "@/lib/parent-numbers";

describe("parseParentPhone (SHARED_RULES 1.3)", () => {
  it.each([
    ["08031234567", "+2348031234567"],
    ["2348031234567", "+2348031234567"],
    ["+234 803 123 4567", "+2348031234567"],
    ["0803-123-4567", "+2348031234567"],
    ["(0803) 123 4567", "+2348031234567"],
    ["+44 7700 900123", "+447700900123"],
  ])("accepts %s as %s", (raw, phone) => expect(parseParentPhone(raw)).toEqual({ ok: true, phone }));

  it.each(["0803ABC4567", "+234803123456x", "08031234567 ext", "O8031234567", "+2348O31234567"])(
    "rejects %s because it contains a letter", (raw) => expect(parseParentPhone(raw).ok).toBe(false));

  it.each(["", "+", "1234567", "+1234567", "+1234567890123456", "080312"])("rejects %s: not + and 8 to 15 digits", (raw) =>
    expect(parseParentPhone(raw).ok).toBe(false));
});
