#!/usr/bin/env node
// Fills a one-time setup code into a release's provisioning JSON (docs/ANDROID_PROVISIONING.md).
// Usage:
//   node scripts/make-qr-payload.mjs <provisioning-json> <8-digit-code>  -> prints the QR payload (one line)
//   node scripts/make-qr-payload.mjs --self-test                         -> runs the built-in checks
// Runs offline and sends nothing anywhere. The output is the text to encode as the setup QR code;
// it holds the setup code, so do not log, save or paste it into a website.
import fs from 'node:fs';

const EXTRAS = 'android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE';
const CHECKSUM = 'android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM';
const LOCATION = 'android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION';
const CODE_KEY = 'aevora.enrol_code';
const PLACEHOLDER = 'ENROL_CODE';

function makePayload(provisioning, code) {
  if (typeof code !== 'string' || !/^\d{8}$/.test(code)) {
    throw new Error('setup code must be exactly 8 digits (no spaces)');
  }
  if (provisioning === null || typeof provisioning !== 'object' || Array.isArray(provisioning)) {
    throw new Error('provisioning JSON must be an object');
  }
  if (!/^[A-Za-z0-9_-]{43}$/.test(provisioning[CHECKSUM] ?? '')) {
    throw new Error(`${CHECKSUM} must be a 43-character URL-safe base64 SHA-256`);
  }
  if (!String(provisioning[LOCATION] ?? '').startsWith('https://')) {
    throw new Error(`${LOCATION} must be an https URL`);
  }
  const extras = provisioning[EXTRAS];
  if (extras === null || typeof extras !== 'object' || extras[CODE_KEY] !== PLACEHOLDER) {
    throw new Error(`${EXTRAS} must hold "${CODE_KEY}": "${PLACEHOLDER}" (use the provisioning JSON from a release)`);
  }
  return JSON.stringify({ ...provisioning, [EXTRAS]: { ...extras, [CODE_KEY]: code } });
}

function selfTest() {
  const base = {
    'android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME': 'org.aevora.kids/.admin.AevoraAdminReceiver',
    [LOCATION]: 'https://github.com/efunnuga-bamidele/aevora-kids/releases/download/v1.0.0/AevoraKids-Android-v1.0.0.apk',
    [CHECKSUM]: 'A'.repeat(42) + '_',
    'android.app.extra.PROVISIONING_SKIP_ENCRYPTION': false,
    [EXTRAS]: { [CODE_KEY]: PLACEHOLDER },
  };
  const snapshot = JSON.stringify(base);
  const failures = [];
  const check = (name, fn) => {
    try {
      fn();
    } catch (e) {
      failures.push(`${name}: ${e.message}`);
    }
  };
  const rejects = (name, prov, code) =>
    check(name, () => {
      let threw = false;
      try {
        makePayload(prov, code);
      } catch {
        threw = true;
      }
      if (!threw) throw new Error('was accepted');
    });

  check('fills the code', () => {
    const out = JSON.parse(makePayload(base, '01234567'));
    if (out[EXTRAS][CODE_KEY] !== '01234567') throw new Error(`code is ${out[EXTRAS][CODE_KEY]}`);
    if (out[CHECKSUM] !== base[CHECKSUM] || out[LOCATION] !== base[LOCATION]) throw new Error('other fields changed');
    if (out['android.app.extra.PROVISIONING_SKIP_ENCRYPTION'] !== false) throw new Error('boolean lost');
  });
  check('output is one line', () => {
    if (makePayload(base, '12345678').includes('\n')) throw new Error('contains a newline');
  });
  check('input is not modified', () => {
    makePayload(base, '12345678');
    if (JSON.stringify(base) !== snapshot) throw new Error('input changed');
  });
  rejects('7 digits rejected', base, '1234567');
  rejects('9 digits rejected', base, '123456789');
  rejects('letters rejected', base, '1234567a');
  rejects('space rejected', base, '1234 5678');
  rejects('trailing newline rejected', base, '12345678\n');
  rejects('missing code rejected', base, undefined);
  rejects('missing extras rejected', { ...base, [EXTRAS]: undefined }, '12345678');
  rejects('already-filled code rejected', { ...base, [EXTRAS]: { [CODE_KEY]: '11111111' } }, '12345678');
  rejects('placeholder checksum rejected', { ...base, [CHECKSUM]: '<url-safe-base64-sha256>' }, '12345678');
  rejects('http location rejected', { ...base, [LOCATION]: 'http://example.com/a.apk' }, '12345678');
  rejects('array rejected', [], '12345678');

  if (failures.length) {
    console.error(`SELF-TEST FAILED (${failures.length}):\n  ${failures.join('\n  ')}`);
    process.exit(1);
  }
  console.log('SELF-TEST PASSED');
}

function main(argv) {
  if (argv.length === 1 && argv[0] === '--self-test') return selfTest();
  if (argv.length !== 2) {
    console.error('usage: node scripts/make-qr-payload.mjs <provisioning-json> <8-digit-code>\n       node scripts/make-qr-payload.mjs --self-test');
    process.exit(2);
  }
  try {
    const provisioning = JSON.parse(fs.readFileSync(argv[0], 'utf8'));
    console.log(makePayload(provisioning, argv[1]));
  } catch (e) {
    console.error(`error: ${e.message}`);
    process.exit(1);
  }
}

main(process.argv.slice(2));
