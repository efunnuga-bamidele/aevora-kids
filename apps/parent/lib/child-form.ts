// Pure validation for the add/edit child form. No I/O, so it is unit-tested (tests/child-form.test.ts).

export const CURRICULUM_ID = "NERDC-2025";
export const CURRENT_SESSION = "2026/2027";
export const PROFILES = ["senior", "early"] as const;
export const CHOOSE_GROUP_LABELS: Record<string, string> = {
  religion: "Religion",
  nigerian_language: "Nigerian language",
  trade: "Trade subject",
};

export type SubjectOption = { id: string; class_level: string; code: string; name: string; category: string; choose_group: string | null };

export type ChildInput = {
  name: string;
  birthYear: number | null;
  profileType: (typeof PROFILES)[number];
  classLevel: string;
  subjectIds: string[]; // every subject the child will take this session
};

/** Same shape check the edit page uses before looking a child up. */
export const UUID_RE = /^[0-9a-f-]{36}$/i;

/** Every subject a child takes: all core subjects of the class, then the validated picks (no repeats). */
export function subjectIdsFor(classSubjects: SubjectOption[], picks: string[]): string[] {
  const ids = classSubjects.filter((s) => s.category === "core").map((s) => s.id);
  for (const id of picks) if (!ids.includes(id)) ids.push(id);
  return ids;
}

export type FormResult = { ok: true; value: ChildInput } | { ok: false; errors: Record<string, string> };

/**
 * Checks the submitted form against the class levels and the subjects of the chosen class.
 * Subjects: every `core` subject of the class, exactly one pick from each choose_group, plus any
 * `optional` subjects ticked. Form fields: name, birth_year, profile_type, class_level,
 * pick_<group> (subject id), optional (subject ids).
 */
export function parseChildForm(form: FormData, classLevels: string[], subjects: SubjectOption[], thisYear: number): FormResult {
  const errors: Record<string, string> = {};
  const name = String(form.get("name") ?? "").trim();
  if (name.length < 1 || name.length > 60) errors.name = "Enter the child's name (up to 60 letters).";

  const by = String(form.get("birth_year") ?? "").trim();
  let birthYear: number | null = null;
  if (by) {
    birthYear = /^\d{4}$/.test(by) ? Number(by) : NaN;
    if (!(birthYear >= thisYear - 25 && birthYear <= thisYear)) errors.birth_year = `Enter a year between ${thisYear - 25} and ${thisYear}.`;
  }

  const profileType = String(form.get("profile_type") ?? "") as ChildInput["profileType"];
  if (!PROFILES.includes(profileType)) errors.profile_type = "Choose a profile.";

  const classLevel = String(form.get("class_level") ?? "");
  if (!classLevels.includes(classLevel)) errors.class_level = "Choose a class.";

  const ofClass = subjects.filter((s) => s.class_level === classLevel);
  const picks: string[] = [];

  const groups = [...new Set(ofClass.map((s) => s.choose_group).filter((g): g is string => !!g))];
  for (const g of groups) {
    const picked = form.getAll(`pick_${g}`).map(String);
    const valid = picked.filter((id) => ofClass.some((s) => s.id === id && s.choose_group === g));
    if (picked.length !== 1 || valid.length !== 1) errors[`pick_${g}`] = `Choose one ${(CHOOSE_GROUP_LABELS[g] ?? g).toLowerCase()}.`;
    else picks.push(valid[0]);
  }

  for (const id of form.getAll("optional").map(String)) {
    if (ofClass.some((s) => s.id === id && s.category === "optional" && !s.choose_group)) {
      picks.push(id);
    } else errors.optional = "One of the optional subjects is not offered in this class.";
  }

  if (Object.keys(errors).length) return { ok: false, errors };
  const subjectIds = subjectIdsFor(ofClass, picks);
  return { ok: true, value: { name, birthYear, profileType, classLevel, subjectIds } };
}
