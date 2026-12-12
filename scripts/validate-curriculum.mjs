#!/usr/bin/env node
// Validates curriculum topic-list files. Usage:
//   node scripts/validate-curriculum.mjs            -> every file under curriculum/nerdc-2025
//   node scripts/validate-curriculum.mjs <file>...  -> only the given files
// Exits 1 and prints every problem if any file is invalid; prints "ALL VALID" otherwise.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const KINDS = new Set(['lesson', 'revision', 'midterm_break', 'exam']);
const CLASS_RE = /^JSS[1-3]$|^SS[1-3]$|^PRY[1-6]$|^KG[1-2]$/;

function listFiles(dir) {
  if (!fs.existsSync(dir)) return [];
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((e) => {
    const p = path.join(dir, e.name);
    return e.isDirectory() ? listFiles(p) : e.name.endsWith('.json') ? [p] : [];
  });
}

function validate(file, subjectCodes) {
  const errs = [];
  let d;
  try {
    d = JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch (e) {
    return [`not valid JSON: ${e.message}`];
  }
  if (d.curriculum !== 'NERDC-2025') errs.push('curriculum must be "NERDC-2025"');
  if (!CLASS_RE.test(d.class_level ?? '')) errs.push(`bad class_level "${d.class_level}"`);
  const dirClass = path.basename(path.dirname(file)).toUpperCase();
  if (d.class_level !== dirClass) errs.push(`class_level ${d.class_level} does not match folder ${dirClass}`);
  if (!subjectCodes.has(d.subject_code)) errs.push(`unknown subject_code "${d.subject_code}"`);
  if (path.basename(file, '.json') !== d.subject_code) errs.push('file name must equal subject_code');
  if (typeof d.subject_name !== 'string' || !d.subject_name) errs.push('missing subject_name');
  if (!['draft', 'approved'].includes(d.status)) errs.push('status must be draft or approved');
  if (!Array.isArray(d.sources) || d.sources.length < 1) errs.push('need at least one source URL');
  if (!Array.isArray(d.terms) || d.terms.length !== 3) {
    errs.push('need exactly 3 terms');
    return errs;
  }
  d.terms.forEach((t, ti) => {
    const tn = ti + 1;
    if (t.term !== tn) errs.push(`terms[${ti}].term should be ${tn}`);
    if (!Array.isArray(t.weeks) || t.weeks.length !== 13) {
      errs.push(`term ${tn}: need exactly 13 weeks`);
      return;
    }
    let lessons = 0;
    t.weeks.forEach((w, wi) => {
      const where = `term ${tn} week ${wi + 1}`;
      if (w.week !== wi + 1) errs.push(`${where}: week number is ${w.week}`);
      if (!KINDS.has(w.kind)) errs.push(`${where}: bad kind "${w.kind}"`);
      const topics = Array.isArray(w.topics) ? w.topics : null;
      if (!topics) errs.push(`${where}: topics must be an array`);
      if (w.kind === 'lesson') {
        lessons++;
        if (!topics || topics.length < 1) errs.push(`${where}: lesson week has no topics`);
        (topics ?? []).forEach((tp, i) => {
          if (typeof tp.title !== 'string' || tp.title.trim().length < 3) errs.push(`${where} topic ${i + 1}: missing title`);
          if (!Array.isArray(tp.subtopics) || tp.subtopics.filter((s) => typeof s === 'string' && s.trim()).length < 2)
            errs.push(`${where} topic ${i + 1}: need at least 2 subtopics`);
        });
      } else if (topics && topics.length) {
        errs.push(`${where}: ${w.kind} week must have no topics`);
      }
    });
    if (lessons < 9) errs.push(`term ${tn}: only ${lessons} lesson weeks (need at least 9)`);
  });
  return errs;
}

const subjects = JSON.parse(fs.readFileSync(path.join(root, 'curriculum/subjects.json'), 'utf8'));
const codes = new Set(subjects.jss.subjects.map((s) => s.code));
const files = process.argv.length > 2 ? process.argv.slice(2).map((f) => path.resolve(f)) : listFiles(path.join(root, 'curriculum/nerdc-2025'));
if (!files.length) {
  console.error('NO FILES FOUND');
  process.exit(1);
}
let bad = 0;
let topicCount = 0;
for (const f of files) {
  const errs = validate(f, codes);
  const rel = path.relative(root, f);
  if (errs.length) {
    bad++;
    console.log(`FAIL ${rel}`);
    errs.forEach((e) => console.log(`  - ${e}`));
  } else {
    const d = JSON.parse(fs.readFileSync(f, 'utf8'));
    const n = d.terms.flatMap((t) => t.weeks).reduce((a, w) => a + w.topics.length, 0);
    topicCount += n;
    console.log(`ok   ${rel} (${n} topics)`);
  }
}
console.log(bad ? `${bad} FILE(S) INVALID` : `ALL VALID: ${files.length} files, ${topicCount} topics`);
process.exit(bad ? 1 : 0);
