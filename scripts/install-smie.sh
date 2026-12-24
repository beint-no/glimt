#!/usr/bin/env bash
# Installs the Smie release this repository builds with on a GitHub runner.
set -euo pipefail
version=2.3.3
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) file=smie-linux-amd64 sha256=1e1135c82e1b9caa7da374879971995bcccd4f9b4b2d0e454a15af941d7ee7f7 ;;
  Darwin-arm64) file=smie-darwin-arm64 sha256=6ef8b070d011de2524170930d17d3e866694e2a2bee55514a14767ba95232a2e ;;
  *) echo "No Smie release for $(uname -s) $(uname -m)" >&2; exit 1 ;;
esac
dir="$RUNNER_TEMP/smie"
mkdir -p "$dir"
curl --fail --silent --show-error --location --retry 3 --retry-all-errors -o "$dir/smie" \
  "https://github.com/beint-no/smie/releases/download/v$version/$file"
echo "$sha256  $dir/smie" | shasum -a 256 --check
chmod +x "$dir/smie"
echo "$dir" >> "$GITHUB_PATH"
