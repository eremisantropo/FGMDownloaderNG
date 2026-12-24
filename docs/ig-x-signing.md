# Persistent APK signing — IG+X lab only

The two CI debug APKs at 59e8257 and b36c650 have different certificates. They cannot update one another, even though their package names agree. Do not remove any installed working app.

The separate release package `com.fgm.downloaderng.localauthlabxstable` is non-debuggable and uses the same IG+X code, not a new engine. The first install requires login in that package; subsequent APKs signed with the same private key and a nondecreasing version code can update in place. Platform sessions can still expire independently.

CI builds and uploads `IG-X-release-unsigned-internal`, not an installable release. A disposable key is used only to test the signing procedure; the signed test files and key are removed. A permanent owner-controlled signing key is not created by this workflow. No key, password, login session or cookie is checked into source, sent to issue comments, or included in artifacts.

## Owner-controlled signer

Use an existing Android SDK build-tools 35+ and JDK on a trusted signing computer. Create or import one dedicated encrypted PKCS#12 keystore outside the checkout; keep a secure owner backup. Do not use the example CI key or Android debug keystore. A forgotten or lost key cannot recreate an Android update identity.

Export only its public certificate and pin its SHA-256 for future signings. The signer takes the expected fingerprint, not a trust-on-first-use fingerprint from the input APK. Set the key alias and password variables securely on that computer (no password literal in shell history); the signing tool uses environment-variable references for apksigner passwords. Example interface:

```sh
# ANDROID_HOME and optionally ANDROID_BUILD_TOOLS point to the installed SDK.
# FGM_KEY_ALIAS, FGM_KEYSTORE_PASSWORD, FGM_KEY_PASSWORD, FGM_CERT_SHA256
# are supplied by the owner-controlled signing environment.
bash tools/sign_ig_x_apk.sh app-release-unsigned.apk /private/path/owner-key.p12 FGMDownloaderNG-IG-X.apk
```

The script verifies the package name, refuses a debuggable or already signed source, aligns before signing, verifies the exact certificate, and refuses to overwrite an existing output. Only the resulting verified signed APK is installable. Do not publish extra test APKs. Clear password variables after signing.

References: [Android apksigner documentation](https://developer.android.com/tools/apksigner), [Android zipalign documentation](https://developer.android.com/tools/zipalign).

Signing alone does not establish that the authorized X post downloads; that still requires a genuine platform test with a legitimate account and download permission. Motori Lab and the Pixel-verified Instagram package are separate and must remain installed.
