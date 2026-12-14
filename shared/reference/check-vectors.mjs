#!/usr/bin/env node
// Runs the reference implementation against every shared test vector.
//   node shared/reference/check-vectors.mjs   -> prints PASS <n> or the failures, exit 1 on any failure
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import * as R from './rules.mjs';

const dir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../test-vectors');
const load = (f) => JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8'));
let pass = 0;
const fails = [];
const check = (name, fn) => {
  try { fn(); pass++; } catch (e) { fails.push(`${name}: ${e.message.split('\n')[0]}`); }
};

const c = load('codes.json');
const key = Buffer.from(c.secret_ascii, 'ascii');
c.hotp.forEach((v) => check(`hotp ${v.counter}`, () => assert.equal(R.hotp(key, v.counter), v.code)));
c.totp.forEach((v) => check(`totp ${v.unix_seconds}`, () => assert.equal(R.totp(key, v.unix_seconds), v.code)));
c.hotp_accept.forEach((v) => check(`hotp_accept ${v.why}`, () => assert.equal(R.acceptHotp(key, v.last_used, v.code), v.accepted_counter)));
c.totp_accept.forEach((v) => check(`totp_accept ${v.why}`, () => assert.equal(R.acceptTotp(key, v.unix_seconds, v.code), v.accepted)));
c.parse_sms.forEach((v) => check(`parse "${v.text}"`, () => assert.deepEqual(R.parseSms(v.text), v.expect)));
c.normalise_phone.forEach((v) => check(`phone ${v.raw}`, () => assert.equal(R.normalisePhone(v.raw), v.expect)));

const r = load('rewards.json');
r.earned_minutes.forEach((v) => check(`earned ${JSON.stringify(v)}`, () => assert.equal(R.earnedMinutes(v.active_minutes, v.quiz_score, v.earn_rate), v.expect)));
r.spend_allowed.forEach((v) => check(`spend ${JSON.stringify(v)}`, () => assert.equal(R.spendAllowed(v.used_today, v.daily_cap, v.requested, v.balance, v.bedtime), v.expect)));
r.rollover_expired.forEach((v) => check(`rollover ${v.balance}`, () => assert.equal(R.rolloverExpired(v.balance, v.rollover_cap), v.expect)));

const d = load('data.json');
d.cases.forEach((v) => check(`data: ${v.name}`, () => assert.deepEqual(R.decideData({ ...v, rules: d.rules }), v.expect)));

const s = load('schedule.json');
const ruleSet = (name) => R.parseRuleSet(s.rule_sets[name]);
s.decide.forEach((v) => check(`schedule: ${v.name}`, () => assert.deepEqual(
  R.decideSchedule({ rules: ruleSet(v.rule_set), app: v.app, always_allowed: v.always_allowed ?? false, now: v.now, state: v.state }), v.expect)));
s.bedtime_until.forEach((v) => check(`bedtime_until: ${v.name}`, () => assert.equal(R.bedtimeUntil(ruleSet(v.rule_set).slots, v.now), v.expect)));

const cm = load('commands.json');
const ckey = Buffer.from(cm.command_key_hex, 'hex');
cm.sign.forEach((v) => check(`sign ${v.command.id}`, () => {
  assert.equal(R.canonicalPayload(v.command.payload), v.canonical_payload);
  assert.equal(R.commandSignature(ckey, v.command), v.signature);
}));
cm.verify.forEach((v) => check(`verify: ${v.why}`, () => assert.equal(R.verifyCommand(ckey, v.command, v.now), v.expect)));

if (fails.length) {
  fails.forEach((f) => console.log('FAIL ' + f));
  console.log(`${fails.length} FAILED, ${pass} passed`);
  process.exit(1);
}
console.log(`PASS ${pass}`);
