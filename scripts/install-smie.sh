#!/usr/bin/env bash
# Installs the Smie release this repository builds with on a GitHub runner.
set -euo pipefail
version=2.4.0
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) file=smie-linux-amd64 sha256=62cd962fd5ec124e6fc567c1ba7f85c5a565075c580ac23ad4f3851518081046 ;;
  Darwin-arm64) file=smie-darwin-arm64 sha256=cec53e56a9219c4278d8c7523c29ee0fd91bd91b9ebbb10b0e6608624ce5bfa5 ;;
  *) echo "No Smie release for $(uname -s) $(uname -m)" >&2; exit 1 ;;
esac
dir="$RUNNER_TEMP/smie"
mkdir -p "$dir"
curl --fail --silent --show-error --location --retry 3 --retry-all-errors -o "$dir/smie" \
  "https://github.com/beint-no/smie/releases/download/v$version/$file"
echo "$sha256  $dir/smie" | shasum -a 256 --check
chmod +x "$dir/smie"
echo "$dir" >> "$GITHUB_PATH"
