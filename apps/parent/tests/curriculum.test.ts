import { describe, expect, it } from "vitest";
import { buildTerm } from "@/lib/curriculum";

describe("buildTerm", () => {
  const topics = [
    { week: 2, ord: 2, title: "B", subtopics: [], status: "approved" },
    { week: 2, ord: 1, title: "A", subtopics: ["x"], status: "draft" },
    { week: 7, ord: 1, title: "ignored", subtopics: [], status: "approved" },
  ];
  const weeks = [{ week: 7, kind: "midterm_break" }, { week: 12, kind: "revision" }, { week: 13, kind: "exam" }];
  const term = buildTerm(weeks, topics);

  it("returns weeks 1-13 in order", () => {
    expect(term.map((w) => w.week)).toEqual([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13]);
  });
  it("lists a lesson week's topics by ord", () => {
    expect(term[1].topics.map((t) => t.title)).toEqual(["A", "B"]);
    expect(term[1].label).toBeNull();
  });
  it("labels non-lesson weeks and drops their topics", () => {
    expect(term[6]).toMatchObject({ label: "Mid-term break", topics: [] });
    expect(term[11].label).toBe("Revision");
    expect(term[12].label).toBe("Exams");
  });
});
