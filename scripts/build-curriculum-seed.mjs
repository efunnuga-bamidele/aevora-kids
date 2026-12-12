#!/usr/bin/env node
// Builds idempotent SQL seed files from curriculum/*.json, one file per subject per class, plus a
// subjects file, and prints the checksum the database must match after loading.
//   node scripts/build-curriculum-seed.mjs
// Output: supabase/seed/nerdc-2025/00-subjects.sql, <class>-<CODE>.sql, expected.json
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const CUR = 'NERDC-2025';
const CLASSES = ['JSS1', 'JSS2'];
const outDir = path.join(root, 'supabase/seed/nerdc-2025');
fs.mkdirSync(outDir, { recursive: true });

const q = (s) => (s === null || s === undefined ? 'null' : `'${String(s).replace(/'/g, "''")}'`);
const arr = (a) => `array[${a.map(q).join(',')}]::text[]`;

const subjects = JSON.parse(fs.readFileSync(path.join(root, 'curriculum/subjects.json'), 'utf8')).jss.subjects;

// 1. every JSS subject for every class (so parents can choose), even before topics exist
const subjRows = CLASSES.flatMap((cl) =>
  subjects.map((s) => `(${q(CUR)},${q(cl)},${q(s.code)},${q(s.name)},${q(s.category)},${q(s.choose_one_of ?? null)})`));
fs.writeFileSync(path.join(outDir, '00-subjects.sql'),
  `insert into public.subject (curriculum_id, class_level, code, name, category, choose_group) values\n${subjRows.join(',\n')}\n` +
  `on conflict (curriculum_id, class_level, code) do update set name = excluded.name, category = excluded.category, choose_group = excluded.choose_group;\n`);

// 2. weeks and topics per subject file
const checkLines = [];
let files = 0, topics = 0, weeks = 0;
for (const cl of CLASSES) {
  const dir = path.join(root, 'curriculum/nerdc-2025', cl.toLowerCase());
  if (!fs.existsSync(dir)) continue;
  for (const f of fs.readdirSync(dir).filter((x) => x.endsWith('.json')).sort()) {
    const d = JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8'));
    const sid = `(select id from public.subject where curriculum_id = ${q(CUR)} and class_level = ${q(cl)} and code = ${q(d.subject_code)})`;
    const weekRows = [], topicRows = [];
    for (const t of d.terms) for (const w of t.weeks) {
      weekRows.push(`(${t.term},${w.week},${q(w.kind)})`);
      w.topics.forEach((tp, i) => {
        topicRows.push(`(${t.term},${w.week},${i + 1},${q(tp.title)},${arr(tp.subtopics)},${q(d.status)})`);
        checkLines.push([cl, d.subject_code, t.term, w.week, i + 1, tp.title, tp.subtopics.join('~')].join('|'));
      });
    }
    weeks += weekRows.length; topics += topicRows.length; files++;
    const sql = `-- ${cl} ${d.subject_name} (${d.status})\n` +
      `insert into public.curriculum_week (subject_id, term, week, kind)\nselect ${sid}, v.term, v.week, v.kind from (values\n${weekRows.join(',\n')}\n) as v(term, week, kind)\n` +
      `on conflict (subject_id, term, week) do update set kind = excluded.kind;\n` +
      `delete from public.topic where subject_id = ${sid} and status = 'draft';\n` +
      `insert into public.topic (subject_id, term, week, ord, title, subtopics, status)\nselect ${sid}, v.term, v.week, v.ord, v.title, v.subtopics, v.status from (values\n${topicRows.join(',\n')}\n) as v(term, week, ord, title, subtopics, status)\n` +
      `on conflict (subject_id, term, week, ord) do update set title = excluded.title, subtopics = excluded.subtopics;\n`;
    fs.writeFileSync(path.join(outDir, `${cl.toLowerCase()}-${d.subject_code}.sql`), sql);
  }
}

// Checksum matched by CHECKSUM_SQL below; byte order ("C" collation) on both sides.
checkLines.sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
const md5 = crypto.createHash('md5').update(checkLines.join('\n')).digest('hex');
const expected = { files, subjects: subjRows.length, weeks, topics, md5 };
fs.writeFileSync(path.join(outDir, 'expected.json'), JSON.stringify(expected, null, 2) + '\n');
console.log(JSON.stringify(expected));
