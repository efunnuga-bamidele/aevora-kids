#!/usr/bin/env bash
# Creates the Aevora Kids release signing key. The owner runs this ONCE, on their own computer.
# Usage: scripts/make-android-keystore.sh [keystore-path]   (default: ~/aevora-kids-release.jks)
# Needs keytool (comes with a JDK). Prompts for the password without echoing it; the password is
# passed to keytool through its environment and is never written to a file or printed.
# Prints the keystore as base64 and the gh commands that store it as GitHub Actions secrets
# (docs/ANDROID_PROVISIONING.md, "Release signing").
set -euo pipefail

repo=efunnuga-bamidele/aevora-kids
alias_name=aevora
keystore=${1:-$HOME/aevora-kids-release.jks}

if ! command -v keytool >/dev/null 2>&1; then
  echo "error: keytool not found. Install a JDK (for example Temurin 17) and run this again." >&2
  exit 1
fi
if [ -e "$keystore" ]; then
  echo "error: $keystore already exists. Refusing to overwrite a signing key." >&2
  echo "A new key means every phone must be set up again; use the existing one if you can." >&2
  exit 1
fi
if [ ! -t 0 ]; then
  echo "error: run this in an interactive terminal (it prompts for a password)." >&2
  exit 1
fi

read -r -s -p "Keystore password (12+ characters): " AEVORA_KS_PASS
echo
read -r -s -p "Repeat the password: " pass_again
echo
if [ "$AEVORA_KS_PASS" != "$pass_again" ]; then
  echo "error: the passwords do not match." >&2
  exit 1
fi
unset pass_again
if [ "${#AEVORA_KS_PASS}" -lt 12 ]; then
  echo "error: use at least 12 characters." >&2
  exit 1
fi
export AEVORA_KS_PASS

umask 077
mkdir -p "$(dirname "$keystore")"
# PKCS12 keystores use one password for the store and the key, so ANDROID_KEY_PASSWORD is the same value.
keytool -genkeypair \
  -keystore "$keystore" -storetype PKCS12 \
  -alias "$alias_name" -keyalg RSA -keysize 4096 -validity 10950 \
  -dname "CN=Aevora Kids, O=Aevora" \
  -storepass:env AEVORA_KS_PASS -keypass:env AEVORA_KS_PASS

checksum=""
if command -v openssl >/dev/null 2>&1; then
  checksum=$(keytool -exportcert -alias "$alias_name" -keystore "$keystore" -storepass:env AEVORA_KS_PASS \
    | openssl dgst -sha256 -binary | openssl base64 | tr '+/' '-_' | tr -d '=')
fi
unset AEVORA_KS_PASS

base64_value=$(base64 < "$keystore" | tr -d '\n')

cat <<EOF

Created $keystore (RSA 4096, valid 30 years, alias "$alias_name").

Keystore as base64 (this is the ANDROID_KEYSTORE_BASE64 secret):
$base64_value

Store the secrets in GitHub (needs the gh CLI, signed in). Each password command asks for the
value; type the password you just chose for both:

  base64 < "$keystore" | tr -d '\n' | gh secret set ANDROID_KEYSTORE_BASE64 --repo $repo
  gh secret set ANDROID_KEYSTORE_PASSWORD --repo $repo
  gh secret set ANDROID_KEY_ALIAS --repo $repo --body $alias_name
  gh secret set ANDROID_KEY_PASSWORD --repo $repo

EOF
if [ -n "$checksum" ]; then
  echo "Signature checksum of this key (every release's provisioning JSON must show this value):"
  echo "  $checksum"
  echo
fi
cat <<EOF
BACK UP THE KEYSTORE AND ITS PASSWORD NOW, offline (for example a USB stick kept at home and a
written copy of the password). Do not put it in the repository or in cloud notes.
If the keystore or its password is lost, no update can be signed with the same key: every
child's phone would have to be factory reset and set up again with a new QR code.
EOF
