#!/usr/bin/env bash
# Installs the Smie release this repository builds with on a GitHub runner.
set -euo pipefail
version=7.0.0
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) file=smie-linux-amd64 sha256=6fcc6533c39aafabc0dc4808de7e31a271316bbfad72a5f703020e6fcf7abc30 ;;
  Darwin-arm64) file=smie-darwin-arm64 sha256=e4f3bd960dc9e8ebccd12966ac7327da890a554419d563768698304fd738f85a ;;
  *) echo "No Smie release for $(uname -s) $(uname -m)" >&2; exit 1 ;;
esac
dir="$RUNNER_TEMP/smie"
mkdir -p "$dir"
curl --fail --silent --show-error --location --retry 3 --retry-all-errors -o "$dir/smie" \
  "https://github.com/beint-no/smie/releases/download/v$version/$file"
echo "$sha256  $dir/smie" | shasum -a 256 --check
chmod +x "$dir/smie"
echo "$dir" >> "$GITHUB_PATH"
