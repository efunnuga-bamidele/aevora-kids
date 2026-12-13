#!/usr/bin/env bash
# Builds the GitHub Release assets for a signed Aevora Kids APK.
# Usage: scripts/android-release-assets.sh <signed-apk> <tag> <out-dir>
# Writes to <out-dir>:
#   AevoraKids-Android-<tag>.apk   the APK, renamed
#   provisioning-<tag>.json        the QR provisioning payload, with "ENROL_CODE" as the code placeholder
#   SHA256SUMS-android.txt         sha256 of the two files above
# Verifies the APK signature with apksigner (APKSIGNER overrides the path; default: newest
# $ANDROID_HOME/build-tools/*/apksigner). Needs coreutils (basenc) and node.
set -euo pipefail

if [ "$#" -ne 3 ]; then
  echo "usage: $0 <signed-apk> <tag> <out-dir>" >&2
  exit 2
fi
apk=$1
tag=$2
out=$3
repo=efunnuga-bamidele/aevora-kids

if ! [[ $tag =~ ^v[0-9A-Za-z._+-]+$ ]]; then
  echo "error: tag '$tag' must start with v and use only letters, digits and . _ + -" >&2
  exit 2
fi

apksigner=${APKSIGNER:-}
if [ -z "$apksigner" ]; then
  apksigner=$(find "${ANDROID_HOME:?ANDROID_HOME is not set}/build-tools" -name apksigner -type f | sort -V | tail -n 1)
fi
if [ -z "$apksigner" ]; then
  echo "error: apksigner not found; set APKSIGNER" >&2
  exit 1
fi

certs=$("$apksigner" verify --print-certs "$apk")
printf '%s\n' "$certs"
# apksigner prints "Signer #1 certificate SHA-256 digest: <hex>" or, per scheme, "V2 Signer: certificate
# SHA-256 digest: <hex>". Every line must name the same certificate: exactly one signer is expected.
hex=$(printf '%s\n' "$certs" | sed -n 's/^.*[Ss]igner.* certificate SHA-256 digest: *\([0-9A-Fa-f]\{64\}\)$/\1/p' \
  | tr 'A-F' 'a-f' | sort -u)
if [ -z "$hex" ] || [ "$(printf '%s\n' "$hex" | wc -l)" -ne 1 ]; then
  echo "error: expected exactly one signing certificate SHA-256 digest in apksigner output, got: ${hex:-none}" >&2
  exit 1
fi
# URL-safe base64 of the certificate's SHA-256, padding removed (docs/ANDROID_PROVISIONING.md).
checksum=$(printf '%s' "$hex" | tr 'a-f' 'A-F' | basenc --base16 -d | basenc --base64url | tr -d '=\n')
echo "PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM: $checksum"

mkdir -p "$out"
apk_name="AevoraKids-Android-$tag.apk"
json_name="provisioning-$tag.json"
cp "$apk" "$out/$apk_name"

URL="https://github.com/$repo/releases/download/$tag/$apk_name" CHECKSUM="$checksum" node -e '
  const p = "android.app.extra.";
  console.log(JSON.stringify({
    [p + "PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME"]: "org.aevora.kids/.admin.AevoraAdminReceiver",
    [p + "PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION"]: process.env.URL,
    [p + "PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM"]: process.env.CHECKSUM,
    [p + "PROVISIONING_SKIP_ENCRYPTION"]: false,
    [p + "PROVISIONING_ADMIN_EXTRAS_BUNDLE"]: { "aevora.enrol_code": "ENROL_CODE" },
  }, null, 2));
' > "$out/$json_name"

(cd "$out" && sha256sum "$apk_name" "$json_name" > SHA256SUMS-android.txt)
cat "$out/$json_name" "$out/SHA256SUMS-android.txt"
