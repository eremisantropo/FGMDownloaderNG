#!/usr/bin/env bash
# Sign a release candidate offline using an owner-controlled keystore.
# Never put the keystore or passphrases in the checkout, an artifact, or a command line.
set -euo pipefail
umask 077
fail() { printf 'SIGNING_FAILURE: %s\n' "$1" >&2; exit 1; }
echo SIGNING_PREFLIGHT
if [[ $# != 3 ]]; then
  echo "Usage: sign_ig_x_apk.sh input-unsigned.apk owner-keystore.p12 output.apk" >&2
  exit 2
fi
: "${ANDROID_HOME:?Android SDK is required}"
: "${FGM_KEY_ALIAS:?Key alias is required}"
: "${FGM_KEYSTORE_PASSWORD:?Enter the keystore password securely in the environment}"
: "${FGM_KEY_PASSWORD:?Enter the key password securely in the environment}"
: "${FGM_CERT_SHA256:?Expected public signing certificate SHA-256 is required}"
[[ "$FGM_CERT_SHA256" =~ ^[0-9a-fA-F]{64}$ ]] || fail cert-fingerprint-shape
expected="$(printf %s "$FGM_CERT_SHA256" | tr '[:upper:]' '[:lower:]')"
unsigned="$1"
keystore="$2"
output="$3"
[[ -f "$unsigned" && -f "$keystore" && ! -e "$output" ]] || fail input-paths
# Accept only the separate release package; do not re-sign other APKs.
analyzer="$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
tools_dir="${ANDROID_BUILD_TOOLS:-$ANDROID_HOME/build-tools/35.0.0}"
[[ -x "$analyzer" && -x "$tools_dir/apksigner" && -x "$tools_dir/zipalign" ]] || fail sdk-tools
[[ "$("$analyzer" manifest application-id "$unsigned")" == com.fgm.downloaderng.localauthlabxstable ]] || fail input-package
[[ "$("$analyzer" manifest debuggable "$unsigned")" == false ]] || fail input-debuggable
if "$tools_dir/apksigner" verify "$unsigned" >/dev/null 2>&1; then
  echo "Expected unsigned release APK." >&2
  exit 3
fi
# Sign in a temporary directory. Fail closed if certificate differs.
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
echo SIGNING_ALIGN
"$tools_dir/zipalign" -f -P 16 4 "$unsigned" "$tmp/aligned.apk"
echo SIGNING_APKSIGNER
"$tools_dir/apksigner" sign --ks "$keystore" --ks-key-alias "$FGM_KEY_ALIAS" \
  --ks-pass env:FGM_KEYSTORE_PASSWORD --key-pass env:FGM_KEY_PASSWORD \
  --v4-signing-enabled false --out "$tmp/signed.apk" "$tmp/aligned.apk"
echo SIGNING_VERIFY
certs="$("$tools_dir/apksigner" verify --print-certs "$tmp/signed.apk")"
actual="$(printf '%s\n' "$certs" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')"
[[ "$actual" == "$expected" ]] || fail certificate-mismatch
[[ "$(printf '%s\n' "$certs" | grep -c '^Signer #[0-9][0-9]* certificate SHA-256 digest: ')" == 1 ]] || fail signer-count
"$tools_dir/zipalign" -c -P 16 4 "$tmp/signed.apk"
[[ "$("$analyzer" manifest application-id "$tmp/signed.apk")" == com.fgm.downloaderng.localauthlabxstable ]] || fail output-package
[[ "$("$analyzer" manifest debuggable "$tmp/signed.apk")" == false ]] || fail output-debuggable
# Never accidentally overwrite an older APK.
(set -o noclobber; cat "$tmp/signed.apk" > "$output")
printf 'Verified release signing certificate: %s\n' "$actual"
