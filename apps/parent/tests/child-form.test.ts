import { describe, expect, it } from "vitest";
import { parseChildForm, type SubjectOption } from "@/lib/child-form";

const s = (id: string, class_level: string, category: string, choose_group: string | null = null): SubjectOption =>
  ({ id, class_level, code: id, name: id, category, choose_group });
const subjects = [
  s("mth1", "JSS1", "core"), s("eng1", "JSS1", "core"),
  s("crs1", "JSS1", "religion", "religion"), s("irs1", "JSS1", "religion", "religion"),
  s("yor1", "JSS1", "nigerian_language", "nigerian_language"), s("igb1", "JSS1", "nigerian_language", "nigerian_language"),
  s("tsp1", "JSS1", "trade", "trade"), s("tfg1", "JSS1", "trade", "trade"),
  s("frn1", "JSS1", "optional"), s("arb1", "JSS1", "optional"),
  s("mth2", "JSS2", "core"), s("crs2", "JSS2", "religion", "religion"),
];
const classes = ["KG2", "JSS1", "JSS2"];
const form = (entries: [string, string][]) => { const f = new FormData(); entries.forEach(([k, v]) => f.append(k, v)); return f; };
const base: [string, string][] = [["name", " Tolu "], ["birth_year", "2014"], ["profile_type", "senior"], ["class_level", "JSS1"]];
const picks: [string, string][] = [["pick_religion", "crs1"], ["pick_nigerian_language", "yor1"], ["pick_trade", "tsp1"]];

describe("parseChildForm", () => {
  it("takes every core subject, one pick per group and the ticked optional subjects", () => {
    const r = parseChildForm(form([...base, ...picks, ["optional", "frn1"]]), classes, subjects, 2026);
    expect(r).toEqual({ ok: true, value: { name: "Tolu", birthYear: 2014, profileType: "senior", classLevel: "JSS1",
      subjectIds: ["mth1", "eng1", "crs1", "yor1", "tsp1", "frn1"] } });
  });

  it("rejects a missing pick for a choose_group", () => {
    const r = parseChildForm(form([...base, ["pick_religion", "crs1"], ["pick_trade", "tsp1"]]), classes, subjects, 2026);
    expect(r.ok).toBe(false);
    expect(!r.ok && r.errors.pick_nigerian_language).toBeTruthy();
  });

  it("rejects two picks in the same group", () => {
    const r = parseChildForm(form([...base, ...picks, ["pick_religion", "irs1"]]), classes, subjects, 2026);
    expect(!r.ok && r.errors.pick_religion).toBeTruthy();
  });

  it("rejects a pick from another group or another class", () => {
    expect(parseChildForm(form([...base, ["pick_religion", "yor1"], ["pick_nigerian_language", "yor1"], ["pick_trade", "tsp1"]]), classes, subjects, 2026).ok).toBe(false);
    expect(parseChildForm(form([...base, ["pick_religion", "crs2"], ["pick_nigerian_language", "yor1"], ["pick_trade", "tsp1"]]), classes, subjects, 2026).ok).toBe(false);
  });

  it("rejects a core or choose-group subject sent as optional", () => {
    expect(parseChildForm(form([...base, ...picks, ["optional", "irs1"]]), classes, subjects, 2026).ok).toBe(false);
  });

  it("allows a class with no subjects loaded yet (KG2)", () => {
    const r = parseChildForm(form([["name", "Ada"], ["profile_type", "early"], ["class_level", "KG2"]]), classes, subjects, 2026);
    expect(r).toEqual({ ok: true, value: { name: "Ada", birthYear: null, profileType: "early", classLevel: "KG2", subjectIds: [] } });
  });

  it("validates name, birth year, profile and class", () => {
    const r = parseChildForm(form([["name", ""], ["birth_year", "20x4"], ["profile_type", "adult"], ["class_level", "SS9"]]), classes, subjects, 2026);
    expect(!r.ok && Object.keys(r.errors).sort()).toEqual(["birth_year", "class_level", "name", "profile_type"]);
  });
});
