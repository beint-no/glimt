#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.15"
# ///
"""Create empty folders for codecs that are not built here, so that Java can be built and tested on one platform.

Without them the build fails, because a release must never miss a bundle. tools/verify-release.py rejects empty ones.
"""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
for platform in ('macos-arm64', 'linux-x64-glibc', 'linux-x64-musl'):
    for codec in ('avif', 'jpeg', 'jpegli', 'png', 'webp', 'heic', 'jxl', 'extra', 'resize'):
        (ROOT / 'native/dist' / platform / codec).mkdir(parents=True, exist_ok=True)
