import "server-only";
// Fetches the latest Aevora Kids release's provisioning JSON (the QR template) from GitHub. The template holds no
// secret, so it is cached for an hour in Next's fetch cache. The filled payload holds a live setup code and is
// returned to the parent who created the code only, never logged or stored.
import { RELEASE_REPO, makeQrPayload, provisioningAssetUrl } from "@/lib/qr-payload";

const LATEST_RELEASE = `https://api.github.com/repos/${RELEASE_REPO}/releases/latest`;
const CACHE = { cache: "force-cache", next: { revalidate: 3600 } } as const;

async function provisioningTemplate(): Promise<unknown> {
  try {
    const release = await fetch(LATEST_RELEASE, { ...CACHE, headers: { accept: "application/vnd.github+json" } });
    if (!release.ok) return null;
    const url = provisioningAssetUrl(await release.json());
    if (!url) return null;
    const asset = await fetch(url, CACHE);
    return asset.ok ? await asset.json() : null;
  } catch {
    return null;
  }
}

/** The setup QR text for this code, or undefined if no valid release has been published. */
export async function setupQrPayload(code: string): Promise<string | undefined> {
  const filled = makeQrPayload(await provisioningTemplate(), code);
  return filled.ok ? filled.value : undefined;
}
