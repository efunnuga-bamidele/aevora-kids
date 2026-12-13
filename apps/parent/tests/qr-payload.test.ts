import { describe, expect, it } from "vitest";
import { checkProvisioning, makeQrPayload, provisioningAssetUrl } from "@/lib/qr-payload";

const P = "android.app.extra.";
const LOCATION = `${P}PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION`;
const EXTRAS = `${P}PROVISIONING_ADMIN_EXTRAS_BUNDLE`;
const TEMPLATE = {
  [`${P}PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME`]: "org.aevora.kids/.admin.AevoraAdminReceiver",
  [LOCATION]: "https://github.com/efunnuga-bamidele/aevora-kids/releases/download/v1.0.0/AevoraKids-Android-v1.0.0.apk",
  [`${P}PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM`]: "A".repeat(42) + "_",
  [`${P}PROVISIONING_SKIP_ENCRYPTION`]: false,
  [EXTRAS]: { "aevora.enrol_code": "ENROL_CODE" },
};
const without = (k: string) => Object.fromEntries(Object.entries(TEMPLATE).filter(([key]) => key !== k));

describe("makeQrPayload", () => {
  it("fills the code and keeps everything else", () => {
    const r = makeQrPayload(TEMPLATE, "01234567");
    expect(r.ok).toBe(true);
    if (!r.ok) return;
    expect(r.value).not.toContain("\n");
    expect(JSON.parse(r.value)).toStrictEqual({ ...TEMPLATE, [EXTRAS]: { "aevora.enrol_code": "01234567" } });
    expect(TEMPLATE[EXTRAS]).toStrictEqual({ "aevora.enrol_code": "ENROL_CODE" });
  });
  it.each(["1234567", "123456789", "1234567a", "1234 5678", "12345678\n", ""])("rejects code %j", (code) => {
    expect(makeQrPayload(TEMPLATE, code).ok).toBe(false);
  });
  it("rejects an invalid template", () => {
    expect(makeQrPayload({ ...TEMPLATE, [EXTRAS]: {} }, "12345678").ok).toBe(false);
  });
});

describe("checkProvisioning", () => {
  it("accepts a release template", () => expect(checkProvisioning(TEMPLATE).ok).toBe(true));
  it("rejects the wrong component", () => {
    expect(checkProvisioning({ ...TEMPLATE, [`${P}PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME`]: "com.evil/.Admin" }).ok).toBe(false);
  });
  it.each([
    "https://evil.example/efunnuga-bamidele/aevora-kids/releases/download/v1/a.apk",
    "https://github.com/someone-else/aevora-kids/releases/download/v1/a.apk",
    "https://github.com.evil.example/efunnuga-bamidele/aevora-kids/releases/download/v1/a.apk",
    "http://github.com/efunnuga-bamidele/aevora-kids/releases/download/v1/a.apk",
    "https://github.com/efunnuga-bamidele/aevora-kids/archive/a.apk",
  ])("rejects download location %s", (url) => {
    expect(checkProvisioning({ ...TEMPLATE, [LOCATION]: url }).ok).toBe(false);
  });
  it.each(["<url-safe-base64-sha256>", "A".repeat(42), "A".repeat(44), "A".repeat(42) + "+", "A".repeat(42) + "="])("rejects checksum %s", (c) => {
    expect(checkProvisioning({ ...TEMPLATE, [`${P}PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM`]: c }).ok).toBe(false);
  });
  it("rejects a missing or filled placeholder", () => {
    expect(checkProvisioning(without(EXTRAS)).ok).toBe(false);
    expect(checkProvisioning({ ...TEMPLATE, [EXTRAS]: {} }).ok).toBe(false);
    expect(checkProvisioning({ ...TEMPLATE, [EXTRAS]: { "aevora.enrol_code": "11111111" } }).ok).toBe(false);
    expect(checkProvisioning({ ...TEMPLATE, [EXTRAS]: { "aevora.enrol_code": "ENROL_CODE", extra: "x" } }).ok).toBe(false);
  });
  it("rejects missing, extra or mistyped fields and non-objects", () => {
    expect(checkProvisioning(without(LOCATION)).ok).toBe(false);
    expect(checkProvisioning({ ...TEMPLATE, [`${P}PROVISIONING_WIFI_SSID`]: "home" }).ok).toBe(false);
    expect(checkProvisioning({ ...TEMPLATE, [`${P}PROVISIONING_SKIP_ENCRYPTION`]: "false" }).ok).toBe(false);
    for (const v of [null, [], "x", 1, undefined]) expect(checkProvisioning(v).ok).toBe(false);
  });
});

describe("provisioningAssetUrl", () => {
  const url = "https://github.com/efunnuga-bamidele/aevora-kids/releases/download/v1.2.0/provisioning-v1.2.0.json";
  const release = {
    tag_name: "v1.2.0",
    assets: [
      { name: "AevoraKids-Android-v1.2.0.apk", browser_download_url: "https://github.com/efunnuga-bamidele/aevora-kids/releases/download/v1.2.0/AevoraKids-Android-v1.2.0.apk" },
      { name: "provisioning-v1.2.0.json", browser_download_url: url },
    ],
  };
  it("finds the provisioning asset of the release's tag", () => expect(provisioningAssetUrl(release)).toBe(url));
  it("returns null without a matching asset", () => {
    expect(provisioningAssetUrl({ ...release, assets: release.assets.slice(0, 1) })).toBeNull();
    expect(provisioningAssetUrl({ ...release, tag_name: "v1.3.0" })).toBeNull();
    expect(provisioningAssetUrl({ ...release, assets: [] })).toBeNull();
  });
  it("returns null for an asset URL outside this repository's release downloads", () => {
    const evil = { ...release, assets: [{ name: "provisioning-v1.2.0.json", browser_download_url: "https://evil.example/provisioning-v1.2.0.json" }] };
    expect(provisioningAssetUrl(evil)).toBeNull();
  });
  it("returns null for malformed responses", () => {
    for (const v of [null, {}, { message: "Not Found" }, { tag_name: "v1", assets: "x" }, { tag_name: "../x", assets: [] }, []])
      expect(provisioningAssetUrl(v)).toBeNull();
  });
});
