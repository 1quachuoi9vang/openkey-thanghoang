#!/usr/bin/env bash
# Exercises release_signing.sh with throwaway keys: test_release_signing.sh <release.apk> <debuggable.apk>
set -euo pipefail

UNSIGNED=$(realpath "$1")
DEBUGGABLE=$(realpath "$2")
SCRIPT="$(cd "$(dirname "$0")" && pwd)/release_signing.sh"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
APKSIGNER=$(find "${SDK:-/nonexistent}/build-tools" -mindepth 2 -maxdepth 2 -name apksigner 2>/dev/null | grep -v -- '-rc' | sort -V | tail -1 || true)
APKSIGNER="${APKSIGNER:-$(command -v apksigner)}"
WORK=$(mktemp -d)
trap 'rm -rf "${WORK}"' EXIT
cd "${WORK}"

export RELEASE_KEYSTORE_PASSWORD="throwaway-test-password" RELEASE_KEY_ALIAS="k"
for name in old new other; do
  keytool -genkeypair -keystore "${name}.jks" -alias k -keyalg RSA -keysize 2048 -validity 30 \
    -dname "CN=${name}" -storepass:env RELEASE_KEYSTORE_PASSWORD 2>/dev/null
done
cert() {
  keytool -exportcert -keystore "$1.jks" -alias k -storepass:env RELEASE_KEYSTORE_PASSWORD 2>/dev/null | sha256sum | cut -d' ' -f1
}
rotate() {
  "${APKSIGNER}" rotate --out "$3" --old-signer --ks "$1.jks" --ks-pass env:RELEASE_KEYSTORE_PASSWORD \
    --new-signer --ks "$2.jks" --ks-pass env:RELEASE_KEYSTORE_PASSWORD
}
rotate old new good.lineage
rotate other new foreign.lineage
OLD_CERT_SHA256=$(cert old)
export OLD_CERT_SHA256

expect_failure() {
  local message="$1" output
  shift
  if output=$("$@" 2>&1); then
    echo "::error::Expected a failure: ${message}" >&2
    exit 1
  fi
  grep -qF "${message}" <<< "${output}" || { echo "${output}" >&2; echo "::error::Wrong failure, expected: ${message}" >&2; exit 1; }
  echo "ok: rejects \"${message}\""
}

export RELEASE_KEYSTORE_PATH="${WORK}/new.jks"
"${SCRIPT}" sign "${UNSIGNED}" good.lineage rotated.apk
echo "ok: rotated APK"

expect_failure "is missing" "${SCRIPT}" sign "${UNSIGNED}" absent.lineage out.apk
expect_failure "does not start at the certificate" "${SCRIPT}" sign "${UNSIGNED}" foreign.lineage out.apk
expect_failure "APK is debuggable" "${SCRIPT}" sign "${DEBUGGABLE}" good.lineage out.apk
expect_failure "RELEASE_KEYSTORE_PASSWORD is not set" env RELEASE_KEYSTORE_PASSWORD= "${SCRIPT}" sign "${UNSIGNED}" good.lineage out.apk

"${APKSIGNER}" sign --ks old.jks --ks-pass env:RELEASE_KEYSTORE_PASSWORD --out oldkey.apk "${UNSIGNED}"
expect_failure "not signed by the expected key alone" "${SCRIPT}" verify oldkey.apk good.lineage
"${SCRIPT}" verify-unrotated oldkey.apk
echo "ok: unrotated APK"
expect_failure "not signed by the expected key alone" "${SCRIPT}" verify-unrotated rotated.apk

# Default rotation floor (Android 13) in apksigner 33+: the old key stays valid on API 29-32.
"${APKSIGNER}" sign --ks old.jks --ks-pass env:RELEASE_KEYSTORE_PASSWORD \
  --next-signer --ks new.jks --ks-pass env:RELEASE_KEYSTORE_PASSWORD --lineage good.lineage \
  --rotation-min-sdk-version 33 --out floor33.apk "${UNSIGNED}"
expect_failure "API 29: APK is not signed by the expected key alone" "${SCRIPT}" verify floor33.apk good.lineage

"${APKSIGNER}" lineage --in good.lineage --out rollback.lineage \
  --signer --ks old.jks --ks-pass env:RELEASE_KEYSTORE_PASSWORD --set-rollback true
expect_failure "grants rollback" "${SCRIPT}" check-lineage rollback.lineage
