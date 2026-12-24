#!/usr/bin/env bash
# Installs the Smie release this repository builds with on a GitHub runner.
set -euo pipefail
version=7.0.2
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) file=smie-linux-amd64 sha256=88e44335541f15b71419782b647e6496ec41f237b5042e8e334fe040de73ad2f ;;
  Darwin-arm64) file=smie-darwin-arm64 sha256=c144c17108f84a807e18c27235b911e1c7f81de3e98866e5f3088700ca936fa2 ;;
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
