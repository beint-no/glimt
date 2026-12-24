#!/usr/bin/env bash
# Installs the Smie release this repository builds with on a GitHub runner.
set -euo pipefail
version=2.3.2
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) file=smie-linux-amd64 sha256=397ec519e87348651edd4c6cd3207ce3d008f76a781b4e0e87b0ed2cb1a22a59 ;;
  Darwin-arm64) file=smie-darwin-arm64 sha256=944781fcf0c7667a6aa755fc7dc9362b2703f5c538a03a9a9133a63bd9ac6c3e ;;
  *) echo "No Smie release for $(uname -s) $(uname -m)" >&2; exit 1 ;;
esac
dir="$RUNNER_TEMP/smie"
mkdir -p "$dir"
curl --fail --silent --show-error --location --retry 3 --retry-all-errors -o "$dir/smie" \
  "https://github.com/beint-no/smie/releases/download/v$version/$file"
echo "$sha256  $dir/smie" | shasum -a 256 --check
chmod +x "$dir/smie"
echo "$dir" >> "$GITHUB_PATH"
