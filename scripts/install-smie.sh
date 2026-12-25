#!/usr/bin/env bash
# Installs the Smie release this repository builds with on a GitHub runner.
set -euo pipefail
version=7.0.4
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) file=smie-linux-amd64 sha256=6b47fcb022391352db4650c2d56b244ae9ef11e4c8d39051af0ccee232af8901 ;;
  Darwin-arm64) file=smie-darwin-arm64 sha256=e8b685efbde3467ffc65dfc26a7d29f99d07dfa25275444152f2ead0c5fe3c67 ;;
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
