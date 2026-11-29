#!/usr/bin/env bash
# Builds the publishable artifacts (theme AAR and plugin jar) twice from a clean tree and fails if any file differs byte for byte.
# Run it locally with ./scripts/check-reproducible.sh; CI runs the same script.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."

# A fixed version, so the version string cannot be the reason two builds differ.
VERSION="${REPRO_VERSION:-0.0.0-repro}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

artifact_hashes() {
  # `|| true`: find exits non-zero when one of the directories does not exist, which pipefail would turn into a failure.
  { find nuadyr-theme/build/outputs/aar nuadyr-theme/build/libs nuadyr-gradle-plugin/build/libs \
      -type f \( -name '*-release.aar' -o -name '*.jar' \) 2>/dev/null || true; } \
    | LC_ALL=C sort \
    | xargs -r sha256sum
}

for pass in 1 2; do
  echo "== Build $pass of 2"
  ./gradlew -Pversion="$VERSION" --no-build-cache clean :nuadyr-theme:assemble :nuadyr-gradle-plugin:assemble
  artifact_hashes > "$WORK/pass$pass.sha256"
  if [ ! -s "$WORK/pass$pass.sha256" ]; then
    echo "No artifacts found after build $pass; the build layout changed?" >&2
    exit 1
  fi
done

echo "== Artifacts"
cat "$WORK/pass1.sha256"

if diff -u "$WORK/pass1.sha256" "$WORK/pass2.sha256"; then
  echo "== Reproducible: both builds produced identical artifacts."
else
  echo "== NOT reproducible: the artifacts above differ between two clean builds." >&2
  exit 1
fi
