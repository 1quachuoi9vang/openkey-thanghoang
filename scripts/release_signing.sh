#!/usr/bin/env bash
# Signs the release APK with the private release key and the rotation lineage from the old public key.
#
#   release_signing.sh check-lineage <lineage>
#   release_signing.sh sign <unsigned.apk> <lineage> <out.apk>
#   release_signing.sh verify <apk> <lineage>
#   release_signing.sh verify-unrotated <apk>    (releases made before the lineage is committed)
#
# `sign` reads RELEASE_KEYSTORE_PATH, RELEASE_KEYSTORE_PASSWORD and RELEASE_KEY_ALIAS, and runs `verify` on its output.
set -euo pipefail

# Certificate of app/openkey-debug.keystore, which signed every APK up to the rotation. Overridden only by the self-test.
OLD_CERT_SHA256="${OLD_CERT_SHA256:-713716c8bd5a953127e38ecf6defdff3d837b36cf9f7b6a86c941b90229afd43}"
# minSdk, last release before signature scheme v3.1, first release with it, targetSdk.
API_LEVELS=(29 32 33 35)

die() {
  echo "::error::$*" >&2
  exit 1
}

tool() {
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" path=""
  if [[ -n "${sdk}" ]]; then
    path=$(find "${sdk}/build-tools" -mindepth 2 -maxdepth 2 -name "$1" 2>/dev/null | grep -v -- '-rc' | sort -V | tail -1)
  fi
  path="${path:-$(command -v "$1" || true)}"
  [[ -n "${path}" ]] || die "$1 not found in ANDROID_HOME build-tools or PATH"
  echo "${path}"
}

lineage_certs() {
  "${APKSIGNER}" lineage --in "$1" --print-certs -v | sed -n 's/.*certificate SHA-256 digest: *//p'
}

check_lineage() {
  local lineage="$1" certs details
  [[ -s "${lineage}" ]] || die "Signing lineage ${lineage} is missing. See \"Release signing\" in AGENTS.md"
  certs=$(lineage_certs "${lineage}")
  [[ $(wc -l <<< "${certs}") -ge 2 ]] || die "Lineage needs the old and the new certificate"
  [[ $(head -1 <<< "${certs}") == "${OLD_CERT_SHA256}" ]] ||
    die "Lineage does not start at the certificate of the installed app; updates would be rejected"
  details=$("${APKSIGNER}" lineage --in "${lineage}" --print-certs -v)
  if grep -qE 'rollback capability *: *true' <<< "${details}"; then
    die "Lineage grants rollback, which would let the old public key sign updates again"
  fi
}

verify() {
  check_lineage "$2"
  verify_signer "$1" "$(lineage_certs "$2" | tail -1)"
}

verify_signer() {
  local apk="$1" expected="$2" api signers badging
  for api in "${API_LEVELS[@]}"; do
    signers=$("${APKSIGNER}" verify --min-sdk-version "${api}" --max-sdk-version "${api}" --print-certs "${apk}" |
      sed -n 's/.*certificate SHA-256 digest: *//p' | sort -u)
    [[ "${signers}" == "${expected}" ]] || die "API ${api}: APK is not signed by the expected key alone"
  done
  badging=$("${AAPT}" dump badging "${apk}")
  if grep -q '^application-debuggable' <<< "${badging}"; then
    die "APK is debuggable"
  fi
  echo "Signed by ${expected} on API ${API_LEVELS[*]}, not debuggable"
}

sign() {
  local unsigned="$1" lineage="$2" out="$3" name
  for name in RELEASE_KEYSTORE_PATH RELEASE_KEYSTORE_PASSWORD RELEASE_KEY_ALIAS; do
    [[ -n "${!name:-}" ]] || die "${name} is not set. See \"Release signing\" in AGENTS.md"
  done
  check_lineage "${lineage}"
  # Without --rotation-min-sdk-version 28, Android 10-12L would keep trusting the old public key.
  # v1 and v2 would need a signature from the old key, and no supported Android version reads them.
  "${APKSIGNER}" sign \
    --ks "${RELEASE_KEYSTORE_PATH}" --ks-pass env:RELEASE_KEYSTORE_PASSWORD --ks-key-alias "${RELEASE_KEY_ALIAS}" \
    --lineage "${lineage}" --rotation-min-sdk-version 28 \
    --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true --v4-signing-enabled false \
    --out "${out}" "${unsigned}"
  verify "${out}" "${lineage}"
}

APKSIGNER=$(tool apksigner)
AAPT=$(tool aapt)
case "${1:-}:$#" in
  check-lineage:2) check_lineage "$2" ;;
  sign:4) sign "$2" "$3" "$4" ;;
  verify:3) verify "$2" "$3" ;;
  verify-unrotated:2) verify_signer "$2" "${OLD_CERT_SHA256}" ;;
  *) die "Usage: $0 check-lineage <lineage> | sign <unsigned.apk> <lineage> <out.apk> | verify <apk> <lineage> | verify-unrotated <apk>" ;;
esac
