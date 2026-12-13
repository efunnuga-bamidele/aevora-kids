import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

// Android checks this file before letting the Aevora Parent app open aevora-parent.vercel.app links full screen.
// The fingerprint is the release signing certificate's SHA-256 (the same key signs the Kids app; its provisioning
// JSON carries the same value as base64url).
const RELEASE_CERT_BASE64URL = "z1_9boGMzcyFS8JSqb-ZEkj2_F_DWfC10qftX_vKqB0";

describe("assetlinks.json", () => {
  const links = JSON.parse(readFileSync(join(__dirname, "..", "public", ".well-known", "assetlinks.json"), "utf8"));

  it("lets org.aevora.parent handle the site's links", () => {
    expect(links).toHaveLength(1);
    expect(links[0].relation).toEqual(["delegate_permission/common.handle_all_urls"]);
    expect(links[0].target.namespace).toBe("android_app");
    expect(links[0].target.package_name).toBe("org.aevora.parent");
  });

  it("names the release signing certificate", () => {
    const hex = Buffer.from(RELEASE_CERT_BASE64URL, "base64url").toString("hex").toUpperCase();
    const expected = hex.match(/../g)!.join(":");
    expect(links[0].target.sha256_cert_fingerprints).toEqual([expected]);
  });
});
