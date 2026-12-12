# Curriculum topic lists

The structure of every subject, class and term, before any lessons are written.

```
curriculum/
  subjects.json                     subject list per curriculum version
  nerdc-2025/<class>/<CODE>.json    one file per subject per class, e.g. nerdc-2025/jss1/MTH.json
```

## Subject file format

```json
{
  "curriculum": "NERDC-2025",
  "class_level": "JSS1",
  "subject_code": "MTH",
  "subject_name": "Mathematics",
  "status": "draft",
  "sources": ["https://..."],
  "notes": "optional free text",
  "terms": [
    {
      "term": 1,
      "weeks": [
        { "week": 1, "kind": "lesson", "topics": [
          { "title": "Whole numbers: counting and place value",
            "subtopics": ["Counting in millions, billions and trillions", "Place value of digits"] }
        ] },
        { "week": 6, "kind": "midterm_break", "topics": [] },
        { "week": 12, "kind": "revision", "topics": [] },
        { "week": 13, "kind": "exam", "topics": [] }
      ]
    }
  ]
}
```

**Standard term pattern** (used by every file so far): weeks 1–5 `lesson`, week 6 `midterm_break`, weeks 7–11 `lesson`, week 12 `revision`, week 13 `exam` — 10 lesson weeks per term.

## Loading into the database

```
node scripts/validate-curriculum.mjs      # must print ALL VALID
node scripts/build-curriculum-seed.mjs    # writes supabase/seed/nerdc-2025/*.sql and expected.json
```

Run `00-subjects.sql` first, then the subject files. The seed can be re-run: it replaces draft topics. Before any topic is approved or has lessons or progress, the seed must be changed to leave approved topics untouched. Review notes for the current drafts: `docs/CURRICULUM_REVIEW.md`.

Rules (checked by `node scripts/validate-curriculum.mjs`):

- 3 terms, numbered 1–3; each term has weeks 1–13 in order, no gaps.
- `kind` is one of `lesson`, `revision`, `midterm_break`, `exam`.
- Each term has at least 9 `lesson` weeks.
- Every `lesson` week has at least 1 topic; every topic has a `title` and at least 2 `subtopics`.
- Non-lesson weeks have no topics.
- `status` is `draft` until a parent or teacher has reviewed the file, then `approved`.
- At least one `sources` URL.

All files start as **drafts**. They must be checked against the child's school scheme of work before lessons are written.
