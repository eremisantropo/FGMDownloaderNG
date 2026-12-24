#!/usr/bin/env bash
# Disposable key only. Never publish these outputs.
set -euo pipefail
umask 077
[[ $# == 3 ]]
first="$1"
second="$2"
out="$3"
mkdir -p "$out"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
echo SIGNING_FIXTURE_TOOLS
# Pin the supported stable tools when present; don't pick an incomplete preview.
export ANDROID_BUILD_TOOLS="$ANDROID_HOME/build-tools/35.0.0"
if [[ ! -x "$ANDROID_BUILD_TOOLS/apksigner" || ! -x "$ANDROID_BUILD_TOOLS/zipalign" ]]; then
  ANDROID_BUILD_TOOLS=""
  while IFS= read -r candidate; do
    if [[ -x "$candidate/apksigner" && -x "$candidate/zipalign" ]]; then
      ANDROID_BUILD_TOOLS="$candidate"; break
    fi
  done < <(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -Vr)
  [[ -n "$ANDROID_BUILD_TOOLS" ]] || { echo "No complete Android build tools"; exit 1; }
fi
printf 'Android build tools: %s\n' "$(basename "$ANDROID_BUILD_TOOLS")"
echo SIGNING_FIXTURE_GENERATE
FGM_KEYSTORE_PASSWORD="$(openssl rand -hex 24)"
export FGM_KEYSTORE_PASSWORD
export FGM_KEY_PASSWORD="$FGM_KEYSTORE_PASSWORD"
export FGM_KEY_ALIAS=fixture
if ! keytool -genkeypair -storetype PKCS12 -keystore "$tmp/fixture.p12" -alias "$FGM_KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 365 -dname "CN=Disposable CI test fixture" -storepass:env FGM_KEYSTORE_PASSWORD -keypass:env FGM_KEY_PASSWORD >/dev/null 2>&1; then
  echo "Disposable fixture key generation failed"; exit 1
fi
echo SIGNING_FIXTURE_FINGERPRINT
keytool -exportcert -storetype PKCS12 -keystore "$tmp/fixture.p12" -alias "$FGM_KEY_ALIAS" -storepass:env FGM_KEYSTORE_PASSWORD > "$tmp/public.der" 2>/dev/null
FGM_CERT_SHA256="$(sha256sum "$tmp/public.der" | cut -d' ' -f1)"
export FGM_CERT_SHA256
[[ "$FGM_CERT_SHA256" =~ ^[a-f0-9]{64}$ ]]
echo SIGNING_FIXTURE_FIRST
bash tools/sign_ig_x_apk.sh "$first" "$tmp/fixture.p12" "$out/test1.apk"
echo SIGNING_FIXTURE_SECOND
bash tools/sign_ig_x_apk.sh "$second" "$tmp/fixture.p12" "$out/test2.apk"
echo SIGNING_FIXTURE_WRONG_CERTIFICATE
if FGM_CERT_SHA256="$(printf '%064d' 0)" bash tools/sign_ig_x_apk.sh "$first" "$tmp/fixture.p12" "$out/wrong.apk"; then exit 1; fi
test ! -e "$out/wrong.apk"
echo PERSISTENT_SIGNING_PROCEDURE_VERIFIED_WITH_DISPOSABLE_KEY
