#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.15"
# ///
"""All-platform publication gate. Run only after collecting verified CI outputs.

With --if-tagged, only for a commit with a release tag. `smie check` runs it that way.
"""
import hashlib
import json
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'native'))
from source_hash import tree_hash

if '--if-tagged' in sys.argv[1:]:
    try:
        tags = subprocess.run(['git', 'tag', '--points-at', 'HEAD'], cwd=ROOT, text=True,
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL).stdout.split()
    except FileNotFoundError:  # the containers have neither Git nor the repository
        tags = []
    if not any(tag.startswith('v') for tag in tags):
        print('Not a release')
        sys.exit()

LOCK = json.loads((ROOT / 'native/sources.json').read_text())
CODECS = {'avif': ['avif', 'aom', 'dav1d', 'yuv', 'lcms'], 'jpeg': ['jpeg', 'lcms'],
          'jpegli': ['jpegli', 'jpegli-highway', 'jpegli-libjpeg', 'lcms'],
          'png': ['png', 'zlib', 'lcms'], 'webp': ['webp', 'lcms'], 'heic': ['heif', 'de265', 'lcms'],
          'jxl': ['jxl', 'highway', 'brotli', 'lcms'], 'extra': ['magick', 'png', 'zlib', 'lcms'],
          'resize': ['stb']}
for name in sorted({name for sources in CODECS.values() for name in sources}):
    spec = LOCK[name]; archive = ROOT / 'native/.work/archives' / (name + '.tar.gz')
    if 'tree_sha256' in spec:
        actual = tree_hash(archive)
        expected = spec['tree_sha256']
    else: actual = hashlib.sha256(archive.read_bytes()).hexdigest(); expected = spec['sha256']
    if actual != expected: raise RuntimeError('Corresponding source checksum mismatch: ' + name)
    for patch in spec.get('patches', []):
        path = ROOT / 'native/patches' / patch['file']
        if hashlib.sha256(path.read_bytes()).hexdigest() != patch['sha256']:
            raise RuntimeError('Corresponding source patch checksum mismatch: ' + patch['file'])
revisions = set()
runs = set()
workflow_revisions = set()
verified_archives = set()
for platform in ('macos-arm64', 'linux-x64-glibc', 'linux-x64-musl'):
    for codec, sources in CODECS.items():
        folder = ROOT / 'native/dist' / platform / codec
        manifest = dict(line.split('=', 1) for line in (folder / 'manifest.properties').read_text().splitlines() if line)
        suffix = 'dylib' if platform == 'macos-arm64' else 'so'
        if 'libglimt_' + codec + '.' + suffix not in manifest: raise RuntimeError('Missing native bridge: ' + str(folder))
        for filename, expected in manifest.items():
            if Path(filename).name != filename: raise RuntimeError('Unsafe native resource name')
            data = (folder / filename).read_bytes()
            if len(data) < 1024 or hashlib.sha256(data).hexdigest() != expected: raise RuntimeError('Invalid binary: ' + str(folder / filename))
        info = json.loads((folder / 'build-info.json').read_text())
        revisions.add(info.get('commit'))
        provenance = info.get('ci_provenance', {})
        if provenance.get('repository') != 'beint-no/glimt' or not isinstance(provenance.get('run_id'), int):
            raise RuntimeError('Collect release bundles from verified CI using tools/collect-native-release.py')
        runs.add(provenance['run_id'])
        workflow_revisions.add(provenance.get('workflow_commit'))
        archive = ROOT / 'native/.work/release-artifacts' / str(provenance['run_id']) / (platform + '.zip')
        expected_digest = provenance.get('artifact_digest')
        if (archive, expected_digest) not in verified_archives:
            if 'sha256:' + hashlib.sha256(archive.read_bytes()).hexdigest() != expected_digest:
                raise RuntimeError('Collected CI artifact checksum mismatch: ' + platform)
            verified_archives.add((archive, expected_digest))
        if info['platform'] != platform or info['sources'] != {name: LOCK[name] for name in sources}:
            raise RuntimeError('Native source provenance mismatch: ' + str(folder))
        for name in sources:
            if not any((folder / 'licenses').glob(name + '-*')): raise RuntimeError('Missing native notices: ' + name)
        print('Verified', platform, codec)
if (len(revisions) != 1 or len(runs) != 1 or len(workflow_revisions) != 1
        or None in revisions or None in workflow_revisions or 'source-distribution' in revisions):
    raise RuntimeError('Release binaries must all come from the same verified source revision')
revision = revisions.pop()
# Squash merging changes the commit id but must not change native source/build
# inputs after their platform tests. Also reject uncommitted native edits.
subprocess.run(['git', 'diff', '--exit-code', revision, '--', 'native'], cwd=ROOT, check=True,
               stdout=subprocess.DEVNULL)
print('Verified native source revision', revision)
print('Publication gate: all 27 native bundles and corresponding sources verified')
