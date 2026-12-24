#!/usr/bin/env bash
# Installs the Smie release this repository builds with on a GitHub runner.
set -euo pipefail
version=2.4.2
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) file=smie-linux-amd64 sha256=bb3ae33778d0033647ecb15398394f8c3d73dd7879c77d33ccf2f24f172c8f3a ;;
  Darwin-arm64) file=smie-darwin-arm64 sha256=fc3da8bbb20e0fc59a7fe518ddb9de5e727f49d11d7427783d57e32e99354766 ;;
  *) echo "No Smie release for $(uname -s) $(uname -m)" >&2; exit 1 ;;
esac
dir="$RUNNER_TEMP/smie"
mkdir -p "$dir"
curl --fail --silent --show-error --location --retry 3 --retry-all-errors -o "$dir/smie" \
  "https://github.com/beint-no/smie/releases/download/v$version/$file"
echo "$sha256  $dir/smie" | shasum -a 256 --check
chmod +x "$dir/smie"
echo "$dir" >> "$GITHUB_PATH"
