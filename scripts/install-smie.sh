#!/usr/bin/env bash
# Installs the Smie release this repository builds with on a GitHub runner.
set -euo pipefail
version=7.0.1
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) file=smie-linux-amd64 sha256=417283f639d2f0fdcb1684d95f35ec99d5d763b52aad39aa97c6c26b78efb20f ;;
  Darwin-arm64) file=smie-darwin-arm64 sha256=57a2c8b15338db2a28fb556c8b836c010cb463aa1a3e6c99db1f67c308b9a142 ;;
  *) echo "No Smie release for $(uname -s) $(uname -m)" >&2; exit 1 ;;
esac
dir="$RUNNER_TEMP/smie"
mkdir -p "$dir"
curl --fail --silent --show-error --location --retry 3 --retry-all-errors -o "$dir/smie" \
  "https://github.com/beint-no/smie/releases/download/v$version/$file"
if command -v sha256sum >/dev/null; then
  echo "$sha256  $dir/smie" | sha256sum -c -
else
  echo "$sha256  $dir/smie" | shasum -a 256 --check
fi
chmod +x "$dir/smie"
echo "$dir" >> "$GITHUB_PATH"
