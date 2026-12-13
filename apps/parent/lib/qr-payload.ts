// The Android setup QR payload (docs/ANDROID_PROVISIONING.md): checks a release's provisioning-<tag>.json and
// fills in a one-time setup code. Port of scripts/make-qr-payload.mjs, with stricter checks because the
// template is fetched from GitHub at run time. Pure, unit-tested in tests/qr-payload.test.ts.
// The filled payload holds a live setup code: show it only as a QR code on the parent's screen, never log or store it.

export const RELEASE_REPO = "efunnuga-bamidele/aevora-kids";
export const DOWNLOAD_PREFIX = `https://github.com/${RELEASE_REPO}/releases/download/`;

const P = "android.app.extra.";
const COMPONENT = `${P}PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME`;
const LOCATION = `${P}PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION`;
const CHECKSUM = `${P}PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM`;
const SKIP_ENCRYPTION = `${P}PROVISIONING_SKIP_ENCRYPTION`;
const EXTRAS = `${P}PROVISIONING_ADMIN_EXTRAS_BUNDLE`;
const KEYS = [COMPONENT, LOCATION, CHECKSUM, SKIP_ENCRYPTION, EXTRAS];
const COMPONENT_NAME = "org.aevora.kids/.admin.AevoraAdminReceiver";
const CODE_KEY = "aevora.enrol_code";
const PLACEHOLDER = "ENROL_CODE";

type Result<T> = { ok: true; value: T } | { ok: false; error: string };

const isObject = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === "object" && !Array.isArray(v);
const hasExactKeys = (o: Record<string, unknown>, keys: string[]) =>
  Object.keys(o).length === keys.length && keys.every((k) => Object.hasOwn(o, k));

/** Checks a release's provisioning JSON has exactly the expected keys and values, with the code placeholder unfilled. */
export function checkProvisioning(template: unknown): Result<Record<string, unknown>> {
  if (!isObject(template) || !hasExactKeys(template, KEYS)) return { ok: false, error: "unexpected keys" };
  if (template[COMPONENT] !== COMPONENT_NAME) return { ok: false, error: "wrong component name" };
  const location = template[LOCATION];
  if (typeof location !== "string" || !location.startsWith(DOWNLOAD_PREFIX)) return { ok: false, error: "wrong download location" };
  const checksum = template[CHECKSUM];
  if (typeof checksum !== "string" || !/^[A-Za-z0-9_-]{43}$/.test(checksum)) return { ok: false, error: "bad signature checksum" };
  if (typeof template[SKIP_ENCRYPTION] !== "boolean") return { ok: false, error: "bad skip-encryption flag" };
  const extras = template[EXTRAS];
  if (!isObject(extras) || !hasExactKeys(extras, [CODE_KEY]) || extras[CODE_KEY] !== PLACEHOLDER) return { ok: false, error: "code placeholder missing" };
  return { ok: true, value: template };
}

/** The QR text (one line of JSON) with `code` filled in, or an error if the code or template is not valid. */
export function makeQrPayload(template: unknown, code: string): Result<string> {
  if (!/^\d{8}$/.test(code)) return { ok: false, error: "setup code must be exactly 8 digits" };
  const checked = checkProvisioning(template);
  if (!checked.ok) return checked;
  const t = checked.value;
  return { ok: true, value: JSON.stringify({ ...t, [EXTRAS]: { ...(t[EXTRAS] as object), [CODE_KEY]: code } }) };
}

/**
 * The download URL of `provisioning-<tag>.json` from a GitHub "latest release" response, or null if the release
 * has no such asset or the URL is not this repository's release download for that tag.
 */
export function provisioningAssetUrl(release: unknown): string | null {
  if (!isObject(release) || typeof release.tag_name !== "string" || !Array.isArray(release.assets)) return null;
  const tag = release.tag_name;
  if (!/^v[0-9A-Za-z._-]+$/.test(tag)) return null;
  const name = `provisioning-${tag}.json`;
  const asset = release.assets.find((a: unknown) => isObject(a) && a.name === name);
  const url = isObject(asset) ? asset.browser_download_url : undefined;
  return url === `${DOWNLOAD_PREFIX}${tag}/${name}` ? url : null;
}
