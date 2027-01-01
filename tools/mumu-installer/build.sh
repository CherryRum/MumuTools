#!/usr/bin/env bash
# Linux / JDK 17 / Android SDK 36 / Build Tools 36.0.0
# bash tools/mumu-installer/build.sh [--release]
set +x
set -euo pipefail
umask 077

fail() { printf 'Error: %s\n' "$*" >&2; exit 1; }

case "$#:${1:-}" in
  0:) mode=test ;;
  1:--release) mode=release ;;
  *) fail 'Usage: bash build.sh [--release]' ;;
esac

# Keep signing secrets out of subprocess environments. Only the signer needs a password.
if [[ "$mode" == release ]]; then
  if [[ "${GITHUB_ACTIONS:-}" == true ]]; then
    [[ "${GITHUB_EVENT_NAME:-}" == workflow_dispatch && -n "${MUMU_DEFAULT_BRANCH:-}" &&
       "${GITHUB_REF:-}" == "refs/heads/$MUMU_DEFAULT_BRANCH" ]] ||
      fail 'Release signing requires a manual dispatch on the default branch.'
  fi
  [[ -n "${MUMU_KEYSTORE_BASE64:-}" && -n "${MUMU_KEYSTORE_PASSWORD:-}" &&
     -n "${MUMU_KEY_ALIAS:-}" ]] ||
    fail 'Release signing requires MUMU_KEYSTORE_BASE64, MUMU_KEYSTORE_PASSWORD and MUMU_KEY_ALIAS.'
  key_data=$MUMU_KEYSTORE_BASE64
  key_pass=$MUMU_KEYSTORE_PASSWORD
  key_alias=$MUMU_KEY_ALIAS
fi
unset MUMU_KEYSTORE_BASE64 MUMU_KEYSTORE_PASSWORD MUMU_KEY_ALIAS

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
[[ -n "$sdk" ]] || fail 'Set ANDROID_HOME or ANDROID_SDK_ROOT.'
sdk=$(cd -- "$sdk" && pwd -P)
platform="$sdk/platforms/android-36/android.jar"
tools="$sdk/build-tools/36.0.0"
[[ -r "$platform" && -x "$tools/aapt2" && -x "$tools/zipalign" &&
   -r "$tools/lib/d8.jar" && -r "$tools/lib/apksigner.jar" ]] ||
  fail 'Install platforms;android-36 and build-tools;36.0.0 with sdkmanager.'
[[ "$(javac -version 2>&1)" == 'javac 17'* ]] || fail 'Use JDK 17.'

tmp=$(mktemp -d -- "${TMPDIR:-/tmp}/mumu-build.XXXXXXXX")
tmp=$(cd -- "$tmp" && pwd -P)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
mkdir classes gen dex checks

sig="$root/libs/apksig-8.7.3.jar"
if [[ ! -f "$sig" ]]; then
  sig="$tmp/apksig-8.7.3.jar"
  curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
    --retry 3 --output "$sig" \
    'https://dl.google.com/dl/android/maven2/com/android/tools/build/apksig/8.7.3/apksig-8.7.3.jar'
fi
expected=c070ed1394629d74641aa0906f60b2ffa1ee77e6366a1f93437f59717b1aeb89
printf '%s  %s\n' "$expected" "$sig" | sha256sum --check --status ||
  fail 'apksig 8.7.3 SHA-256 mismatch.'

"$tools/aapt2" compile --dir "$root/res" -o res.zip
"$tools/aapt2" link -I "$platform" --manifest "$root/AndroidManifest.xml" --java gen -o resources.apk res.zip
mapfile -d '' -t sources < <(find "$root/src" gen -type f -name '*.java' -print0 | LC_ALL=C sort -z)
javac -encoding UTF-8 --release 11 -classpath "$platform:$sig" -d classes "${sources[@]}"
jar cf app.jar -C classes .
java -cp "$tools/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 28 \
  --lib "$platform" --output dex app.jar "$sig"
jar uf resources.apk -C dex classes.dex
"$tools/zipalign" -f 4 resources.apk aligned.apk

key="$tmp/signing.p12"
if [[ "$mode" == release ]]; then
  printf '%s' "$key_data" | base64 --decode > "$key" || fail 'Invalid keystore encoding.'
  unset key_data
else
  key_alias=mumu-test
  key_pass=$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')
  MUMU_PASS="$key_pass" keytool -genkeypair -noprompt -alias "$key_alias" \
    -dname 'CN=Mumu Installer Temporary Test' -keystore "$key" -storetype PKCS12 \
    -storepass:env MUMU_PASS -keyalg RSA -keysize 3072 -validity 365 >/dev/null 2>&1 ||
    fail 'Could not create the temporary test keystore.'
fi

apk="MumuInstaller-$mode.apk"
MUMU_PASS="$key_pass" java -jar "$tools/lib/apksigner.jar" sign \
  --ks "$key" --ks-type PKCS12 --ks-key-alias "$key_alias" \
  --ks-pass env:MUMU_PASS --key-pass env:MUMU_PASS \
  --v4-signing-enabled false --out "$apk" aligned.apk >/dev/null 2>&1 ||
  fail 'Signing failed. Check the PKCS12 store, alias and password.'
unset key_pass key_alias
rm -f -- "$key"
java -jar "$tools/lib/apksigner.jar" verify --verbose "$apk"
"$tools/zipalign" -c 4 "$apk"

javac -encoding UTF-8 --release 11 -classpath "classes:$sig" -d checks "$root/tests/ArchiveCheck.java"
java -Dfile.encoding=UTF-8 -Djava.io.tmpdir="$tmp" -cp "checks:classes:$sig" \
  cn.pocket.installer.ArchiveCheck "$tmp/$apk"
mkdir -p "$root/build"
install -m 0644 "$apk" "$root/build/$apk"
sha256sum "$root/build/$apk"
