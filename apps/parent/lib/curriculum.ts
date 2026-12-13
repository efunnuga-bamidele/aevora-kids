// Pure shaping of curriculum rows into the 13-week term view. No I/O, so it is unit-tested (tests/curriculum.test.ts).

export const WEEKS = 13;
export const KIND_LABELS: Record<string, string> = {
  midterm_break: "Mid-term break",
  revision: "Revision",
  exam: "Exams",
};

export type WeekRow = { week: number; kind: string };
export type TopicRow = { week: number; ord: number; title: string; subtopics: string[]; status: string };
export type TermWeek = { week: number; kind: string; label: string | null; topics: TopicRow[] };

/** Weeks 1-13 in order. A week with no curriculum_week row is treated as a lesson week; topics sort by ord. */
export function buildTerm(weeks: WeekRow[], topics: TopicRow[]): TermWeek[] {
  const kindOf = new Map(weeks.map((w) => [w.week, w.kind]));
  return Array.from({ length: WEEKS }, (_, i) => {
    const week = i + 1;
    const kind = kindOf.get(week) ?? "lesson";
    return {
      week,
      kind,
      label: kind === "lesson" ? null : KIND_LABELS[kind] ?? kind,
      topics: kind === "lesson" ? topics.filter((t) => t.week === week).sort((a, b) => a.ord - b.ord) : [],
    };
  });
}
