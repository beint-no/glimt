#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.15"
# dependencies = ["meson==1.13.1"]
# ///
"""Build Glimt's native codecs from pinned source. No host codec is used."""
import argparse
from functools import cache
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tarfile
import tempfile
import time
import urllib.error
import urllib.request
from source_hash import fresh_tree, tree_hash

ROOT = Path(__file__).resolve().parent
LOCK = json.loads((ROOT / 'sources.json').read_text())
parser = argparse.ArgumentParser()
parser.add_argument('--platform', default='macos-arm64' if platform.system() == 'Darwin' else 'linux-x64-musl')
parser.add_argument('--codecs', default='avif,jpeg,jpegli,png,webp,heic,jxl,extra,resize')
parser.add_argument('--jobs', type=int, default=min(8, os.cpu_count() or 2))
parser.add_argument('--sanitize', action='store_true', help='Build instrumented codecs in a separate output tree')
parser.add_argument('--resize-avx2', action='store_true', help='Enable AVX2 for the resize bridge even outside linux-x64-musl')
parser.add_argument('--fetch-sources', action='store_true', help='Download and verify every pinned source archive, then stop')
args = parser.parse_args()
WORK = ROOT / '.work'
flavor = args.platform + ('-sanitized' if args.sanitize else '')
PREFIX = WORK / flavor / 'prefix'
BUILD = WORK / flavor / 'build'
DIST = WORK / 'sanitized' / args.platform if args.sanitize else ROOT / 'dist' / args.platform
PREFIX.mkdir(parents=True, exist_ok=True)
BUILD.mkdir(parents=True, exist_ok=True)
ENV = os.environ.copy()
ENV['PKG_CONFIG_LIBDIR'] = str(PREFIX / 'lib/pkgconfig')
ENV['PKG_CONFIG_PATH'] = str(PREFIX / 'lib/pkgconfig')
ENV['CMAKE_PREFIX_PATH'] = str(PREFIX)
if args.sanitize:
    for variable in ('CFLAGS', 'CXXFLAGS', 'LDFLAGS'):
        ENV[variable] = '-fsanitize=address,undefined -fno-omit-frame-pointer'
if platform.system() == 'Darwin':
    ENV['MACOSX_DEPLOYMENT_TARGET'] = '26.0'

def run(command, cwd=None):
    print('+', ' '.join(map(str, command)), flush=True)
    subprocess.run(list(map(str, command)), cwd=cwd, env=ENV, check=True)

def download(url, target, attempts=4):
    request = urllib.request.Request(url, headers={'User-Agent': 'glimt-native-build'})
    for attempt in range(1, attempts + 1):
        try:
            with urllib.request.urlopen(request, timeout=120) as stream:
                data = stream.read()
            temporary = target.with_suffix(target.suffix + '.tmp')
            temporary.write_bytes(data)
            temporary.replace(target)
            return
        except (urllib.error.URLError, TimeoutError, ConnectionError) as error:
            retryable = not isinstance(error, urllib.error.HTTPError) or error.code in (408, 429, 500, 502, 503, 504)
            if not retryable or attempt == attempts:
                raise
            delay = 2 ** attempt
            print(f'Download failed ({error}); retrying in {delay}s [{attempt}/{attempts}]', flush=True)
            time.sleep(delay)

def source_stamp(name):
    spec = LOCK[name]
    return ':'.join([spec.get('tree_sha256', spec['sha256']), *(patch['sha256'] for patch in spec.get('patches', []))])

def build_tree(name, sources):
    # Name every source whose files or installed headers the tree compiles.
    return fresh_tree(BUILD / name, {source_name: source_stamp(source_name) for source_name in sources})

@cache  # Verify each source and its patches once per build invocation.
def source(name):
    spec = LOCK[name]
    archive = WORK / 'archives' / (name + '.tar.gz')
    archive.parent.mkdir(parents=True, exist_ok=True)
    expected = spec.get('tree_sha256', spec['sha256'])

    def matches_lock(path):
        if 'tree_sha256' in spec:
            return tree_hash(path) == expected
        with path.open('rb') as stream:
            return hashlib.file_digest(stream, 'sha256').hexdigest() == expected

    try:
        cached = archive.is_file() and matches_lock(archive)
    except (tarfile.TarError, EOFError):
        cached = False
    if not cached:
        with tempfile.TemporaryDirectory(dir=archive.parent) as staging:
            candidate = Path(staging) / archive.name
            download(spec['url'], candidate)
            if not matches_lock(candidate):
                raise RuntimeError('Source checksum mismatch: ' + name)
            candidate.replace(archive)
    patches = []
    for patch in spec.get('patches', []):
        path = ROOT / 'patches' / patch['file']
        if hashlib.sha256(path.read_bytes()).hexdigest() != patch['sha256']:
            raise RuntimeError('Source patch checksum mismatch: ' + patch['file'])
        patches.append(path)
    target = WORK / 'src' / name
    stamp = target / '.glimt-source-sha256'
    if not stamp.exists() or stamp.read_text() != source_stamp(name):
        if target.exists(): shutil.rmtree(target)
        target.mkdir(parents=True)
        now = int(time.time())
        with tarfile.open(archive) as tar:
            for entry in tar.getmembers():
                parts = Path(entry.name).parts
                if spec.get('strip', True):
                    if len(parts) < 2: continue
                    entry.name = str(Path(*parts[1:]))
                if entry.mtime > now:
                    entry.mtime = now
                tar.extract(entry, target, filter='data')
        for path in patches: run(['patch', '-t', '-p1', '-i', path], cwd=target)
        stamp.write_text(source_stamp(name))
    return target

def cmake(name, options=(), uses=()):
    src = source(name)
    tree = build_tree(name, [name, *uses])
    run(['cmake', '-S', src, '-B', tree, '-G', 'Ninja',
         '-DCMAKE_BUILD_TYPE=Release', '-DCMAKE_POSITION_INDEPENDENT_CODE=ON',
         '-DCMAKE_INSTALL_PREFIX=' + str(PREFIX), '-DCMAKE_INSTALL_LIBDIR=lib',
         '-DCMAKE_PREFIX_PATH=' + str(PREFIX), '-DBUILD_SHARED_LIBS=OFF',
         '-DBUILD_TESTING=OFF', *options])
    run(['cmake', '--build', tree, '--parallel', args.jobs])
    run(['cmake', '--install', tree])

@cache  # Several codecs share the exact same Little CMS build and install.
def meson(name, options=()):
    src = source(name)
    tree = build_tree(name, [name])
    command = ['meson', 'setup', tree, src, '--prefix=' + str(PREFIX), '--libdir=lib',
               '--buildtype=release', '--default-library=static', '-Db_staticpic=true', *options]
    if (tree / 'build.ninja').exists(): command.append('--reconfigure')
    run(command)
    run(['meson', 'compile', '-C', tree, '-j', args.jobs])
    run(['meson', 'install', '-C', tree])

@cache  # png and extra share these.
def png_libraries():
    cmake('zlib', ['-DZLIB_BUILD_TESTING=OFF', '-DZLIB_BUILD_SHARED=OFF', '-DZLIB_BUILD_STATIC=ON'])
    cmake('png', ['-DPNG_SHARED=OFF', '-DPNG_STATIC=ON', '-DPNG_TESTS=OFF', '-DPNG_TOOLS=OFF',
                  '-DZLIB_LIBRARY=' + str(PREFIX / 'lib/libz.a'), '-DZLIB_INCLUDE_DIR=' + str(PREFIX / 'include')],
          uses=['zlib'])
    meson('lcms', ('-Dtests=disabled', '-Dutils=false'))

def notices(codec, names):
    target = DIST / codec / 'licenses'
    target.mkdir(parents=True, exist_ok=True)
    for name in names:
        src = source(name)
        files = [p for p in src.rglob('*') if p.is_file() and
                 (p.name.upper().startswith(('LICENSE', 'COPYING', 'NOTICE', 'PATENTS')) or p.name == 'README.ijg') and
                 '.git' not in p.parts and 'build' not in p.parts]
        for item in files: shutil.copy2(item, target / (name + '-' + str(item.relative_to(src)).replace('/', '_')))
    if args.platform.startswith('linux'):
        for item in (ROOT / 'licenses').iterdir(): shutil.copy2(item, target / ('gcc-' + item.name))
    revision = subprocess.run(['git', '-C', str(ROOT), 'rev-parse', 'HEAD'], text=True, capture_output=True)
    (DIST / codec / 'build-info.json').write_text(json.dumps({
        'platform': args.platform, 'sources': {name: LOCK[name] for name in names},
        'compiler': subprocess.check_output([ENV.get('CC', 'cc'), '--version'], text=True).splitlines()[0],
        'commit': revision.stdout.strip() if revision.returncode == 0 else 'source-distribution',
        'recipe': 'https://github.com/beint-no/glimt/tree/main/native',
    }, indent=2) + '\n')

def bridge(codec, libraries, shared=(), cflags=()):
    target = DIST / codec
    if target.exists(): shutil.rmtree(target)
    target.mkdir(parents=True)
    obj = BUILD / (codec + '-bridge.o')
    cpp = (ROOT / 'src' / (codec + '.cc')).exists()
    source_file = ROOT / 'src' / (codec + ('.cc' if cpp else '.c'))
    compiler = ENV.get('CXX', 'c++') if cpp else ENV.get('CC', 'cc')
    standard = '-std=c++17' if cpp else '-std=c11'
    instrumentation = ['-fsanitize=address,undefined', '-fno-omit-frame-pointer'] if args.sanitize else []
    optimization = ['-O1', '-g', *instrumentation] if args.sanitize else ['-O3']
    if codec in LOCK:
        cflags = [*cflags, f'-DGLIMT_SOURCE_VERSION="{LOCK[codec]["version"]}"']
    run([compiler, standard, *optimization, '-fPIC', '-fvisibility=hidden', '-Wall', '-Wextra', '-Werror',
         '-I' + str(PREFIX / 'include'), *cflags, '-c', source_file, '-o', obj])
    suffix = 'dylib' if platform.system() == 'Darwin' else 'so'
    output = target / ('libglimt_' + codec + '.' + suffix)
    flags = ['-dynamiclib', '-Wl,-install_name,@loader_path/' + output.name] if suffix == 'dylib' else [
        '-shared', '-Wl,-z,relro,-z,now', '-Wl,--exclude-libs,ALL', '-static-libstdc++', '-static-libgcc', '-Wl,-rpath,$ORIGIN']
    if suffix == 'so': libraries = ['-Wl,--start-group', *libraries, '-Wl,--end-group']
    run([ENV.get('CXX', 'c++'), *flags, *instrumentation, '-o', output, obj, *libraries, '-lm', '-pthread'])
    for name in shared:
        # The prefix can also hold older versions; the plain name links to the current one.
        item = (PREFIX / 'lib' / (name + '.' + suffix)).resolve(strict=True)
        shutil.copy2(item, target / item.name)
    if suffix == 'dylib':
        for item in target.glob('*.dylib'):
            run(['install_name_tool', '-id', '@loader_path/' + item.name, item])
            dependencies = subprocess.check_output(['otool', '-L', item], text=True).splitlines()[1:]
            for line in dependencies:
                path = line.strip().split(' (')[0]
                if path.startswith(str(PREFIX)) or path.startswith('@rpath/'):
                    bundled = PREFIX / 'lib' / Path(path).name
                    if bundled.exists() and (target / bundled.resolve().name).exists():
                        run(['install_name_tool', '-change', path, '@loader_path/' + bundled.resolve().name, item])
            if not args.sanitize:
                run(['strip', '-S', '-x', item])
            run(['codesign', '--force', '--sign', '-', item])
    else:
        for item in target.glob('*.so*'):
            run(['patchelf', '--set-rpath', '$ORIGIN', item])
            for dependency in subprocess.check_output(['patchelf', '--print-needed', item], text=True).splitlines():
                bundled = PREFIX / 'lib' / dependency
                if bundled.exists() and (target / bundled.resolve().name).exists():
                    run(['patchelf', '--replace-needed', dependency, bundled.resolve().name, item])
            if not args.sanitize:
                run(['strip', '--strip-unneeded', item])
    manifest = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(target.iterdir())
                if p.is_file() and (p.name.endswith('.dylib') or '.so' in p.name)}
    (target / 'manifest.properties').write_text(''.join(name + '=' + digest + '\n' for name, digest in manifest.items()))

if args.fetch_sources:
    for name in LOCK: source(name)
    raise SystemExit(0)

for codec in args.codecs.split(','):
    print('BUILDING CODEC', codec, flush=True)
    if codec == 'avif':
        aom = source('aom'); yuv = source('yuv'); dav1d = source('dav1d')
        avif_src = source('avif')
        dav1d_link = avif_src / 'ext/dav1d'
        if not dav1d_link.exists(): dav1d_link.symlink_to(dav1d, target_is_directory=True)
        # libaom 3.15 split ENABLE_APPS out of ENABLE_EXAMPLES, which libavif
        # already disables; without this it would build aomenc and aomdec.
        cmake('avif', ['-DENABLE_APPS=OFF', '-DAVIF_CODEC_AOM=LOCAL', '-DAVIF_CODEC_AOM_DECODE=OFF', '-DAVIF_CODEC_DAV1D=LOCAL',
                      '-DAVIF_LIBYUV=LOCAL', '-DAVIF_BUILD_APPS=OFF', '-DAVIF_BUILD_TESTS=OFF', '-DAVIF_BUILD_EXAMPLES=OFF',
                      '-DFETCHCONTENT_SOURCE_DIR_LIBAOM=' + str(aom), '-DFETCHCONTENT_SOURCE_DIR_LIBYUV=' + str(yuv)],
              uses=['aom', 'dav1d', 'yuv'])
        archives = []
        for filename in ('libavif.a', 'libyuv.a', 'libaom.a', 'libdav1d.a'):
            matches = sorted((BUILD / 'avif').rglob(filename))
            if not matches: raise RuntimeError('Missing AVIF dependency ' + filename)
            archives.append(matches[0])
        meson('lcms', ('-Dtests=disabled', '-Dutils=false'))
        bridge(codec, [*archives, PREFIX / 'lib/liblcms2.a'])
        notices(codec, ['avif', 'aom', 'dav1d', 'yuv', 'lcms'])
    elif codec == 'jpeg':
        cmake('jpeg', ['-DENABLE_SHARED=OFF', '-DWITH_TOOLS=OFF', '-DWITH_TESTS=OFF', '-DREQUIRE_SIMD=ON'])
        meson('lcms', ('-Dtests=disabled', '-Dutils=false'))
        bridge(codec, [PREFIX / 'lib/libturbojpeg.a', PREFIX / 'lib/liblcms2.a'])
        notices(codec, ['jpeg', 'lcms'])
    elif codec == 'jpegli':
        jpegli = source('jpegli')
        for name, folder in (('highway', 'jpegli-highway'), ('libjpeg-turbo', 'jpegli-libjpeg')):
            dependency = source(folder)
            link = jpegli / 'third_party' / name
            if not link.is_symlink():
                if link.exists(): shutil.rmtree(link)
                link.symlink_to(dependency, target_is_directory=True)
        meson('lcms', ('-Dtests=disabled', '-Dutils=false'))
        jpegli_build = build_tree('jpegli', ['jpegli', 'jpegli-highway', 'jpegli-libjpeg', 'lcms'])
        run(['cmake', '-S', jpegli, '-B', jpegli_build, '-G', 'Ninja',
             '-DCMAKE_BUILD_TYPE=Release', '-DCMAKE_POSITION_INDEPENDENT_CODE=ON',
             '-DCMAKE_PREFIX_PATH=' + str(PREFIX), '-DBUILD_SHARED_LIBS=OFF', '-DBUILD_TESTING=OFF',
             '-DJPEGLI_ENABLE_FUZZERS=OFF', '-DJPEGLI_ENABLE_DEVTOOLS=OFF', '-DJPEGLI_ENABLE_TOOLS=OFF',
             '-DJPEGLI_ENABLE_JPEGLI_LIBJPEG=OFF', '-DJPEGLI_ENABLE_DOXYGEN=OFF', '-DJPEGLI_ENABLE_MANPAGES=OFF',
             '-DJPEGLI_ENABLE_BENCHMARK=OFF', '-DJPEGLI_ENABLE_JNI=OFF', '-DJPEGLI_ENABLE_SJPEG=OFF',
             '-DJPEGLI_ENABLE_OPENEXR=OFF', '-DJPEGLI_ENABLE_SKCMS=OFF', '-DJPEGLI_ENABLE_TCMALLOC=OFF',
             '-DJPEGLI_WARNINGS_AS_ERRORS=OFF', '-DJPEGLI_FORCE_SYSTEM_LCMS2=ON',
             '-DJPEGLI_VERSION=' + LOCK['jpegli']['version'],
             '-DLCMS2_LIBRARY=' + str(PREFIX / 'lib/liblcms2.a'), '-DLCMS2_INCLUDE_DIR=' + str(PREFIX / 'include'),
             '-DCMAKE_DISABLE_FIND_PACKAGE_ZLIB=ON', '-DCMAKE_DISABLE_FIND_PACKAGE_PNG=ON',
             '-DCMAKE_DISABLE_FIND_PACKAGE_GIF=ON', '-DCMAKE_DISABLE_FIND_PACKAGE_JPEG=ON'])
        run(['cmake', '--build', jpegli_build, '--parallel', args.jobs, '--target', 'jpegli-static'])
        bridge(codec, [jpegli_build / 'lib/libjpegli-static.a', jpegli_build / 'third_party/highway/libhwy.a',
                       PREFIX / 'lib/liblcms2.a'],
               cflags=['-I' + str(jpegli), '-I' + str(jpegli_build / 'lib/include'),
                       '-I' + str(jpegli_build / 'lib/include/jpegli')])
        notices(codec, ['jpegli', 'jpegli-highway', 'jpegli-libjpeg', 'lcms'])
    elif codec == 'png':
        png_libraries()
        bridge(codec, [PREFIX / 'lib/libpng16.a', PREFIX / 'lib/libz.a', PREFIX / 'lib/liblcms2.a'])
        notices(codec, ['png', 'zlib', 'lcms'])
    elif codec == 'webp':
        cmake('webp', ['-DWEBP_BUILD_ANIM_UTILS=OFF', '-DWEBP_BUILD_CWEBP=OFF', '-DWEBP_BUILD_DWEBP=OFF',
                       '-DWEBP_BUILD_GIF2WEBP=OFF', '-DWEBP_BUILD_IMG2WEBP=OFF', '-DWEBP_BUILD_VWEBP=OFF',
                       '-DWEBP_BUILD_WEBPINFO=OFF', '-DWEBP_BUILD_WEBPMUX=OFF', '-DWEBP_BUILD_EXTRAS=OFF'])
        meson('lcms', ('-Dtests=disabled', '-Dutils=false'))
        bridge(codec, [PREFIX / 'lib/libwebpdemux.a', PREFIX / 'lib/libwebp.a', PREFIX / 'lib/libsharpyuv.a',
                       PREFIX / 'lib/liblcms2.a'])
        notices(codec, ['webp', 'lcms'])
    elif codec == 'heic':
        runtime_flags = [] if platform.system() == 'Darwin' else ['-DCMAKE_SHARED_LINKER_FLAGS=-static-libstdc++ -static-libgcc']
        cmake('de265', ['-DBUILD_SHARED_LIBS=ON', '-DENABLE_SDL=OFF', '-DENABLE_DECODER=OFF', '-DENABLE_ENCODER=OFF', *runtime_flags])
        cmake('heif', ['-DBUILD_SHARED_LIBS=ON', '-DENABLE_PLUGIN_LOADING=OFF', '-DWITH_LIBDE265=ON',
                      '-DWITH_X265=OFF', '-DWITH_X264=OFF', '-DWITH_OpenH264_DECODER=OFF', '-DWITH_AOM_DECODER=OFF',
                      '-DWITH_AOM_ENCODER=OFF', '-DWITH_DAV1D=OFF', '-DWITH_LIBSHARPYUV=OFF', '-DWITH_EXAMPLES=OFF',
                      '-DWITH_GDK_PIXBUF=OFF', '-DBUILD_DOCUMENTATION=OFF', '-DENABLE_PARALLEL_TILE_DECODING=OFF', *runtime_flags],
              uses=['de265'])
        meson('lcms', ('-Dtests=disabled', '-Dutils=false'))
        suffix = 'dylib' if platform.system() == 'Darwin' else 'so'
        bridge(codec, [PREFIX / 'lib' / ('libheif.' + suffix), PREFIX / 'lib/liblcms2.a'], ['libheif', 'libde265'])
        notices(codec, ['heif', 'de265', 'lcms'])
    elif codec == 'jxl':
        jxl = source('jxl')
        for name in ('highway', 'brotli'):
            dependency = source(name)
            link = jxl / 'third_party' / name
            if not link.is_symlink():
                if link.exists(): shutil.rmtree(link)
                link.symlink_to(dependency, target_is_directory=True)
        meson('lcms', ('-Dtests=disabled', '-Dutils=false'))
        cmake('jxl', ['-DJPEGXL_ENABLE_' + name + '=OFF' for name in
                     ('TOOLS', 'DEVTOOLS', 'DOXYGEN', 'MANPAGES', 'BENCHMARK', 'EXAMPLES', 'JNI', 'SJPEG',
                      'OPENEXR', 'SKCMS', 'VIEWERS', 'TCMALLOC', 'PLUGINS', 'TRANSCODE_JPEG', 'FUZZERS')] +
                    ['-DJPEGXL_FORCE_SYSTEM_LCMS2=ON', '-DLCMS2_LIBRARY=' + str(PREFIX / 'lib/liblcms2.a')],
              uses=['highway', 'brotli', 'lcms'])
        archives = []
        for name in ('libjxl.a', 'libjxl_cms.a', 'libbrotlidec.a', 'libbrotlicommon.a', 'libhwy.a'):
            matches = sorted((BUILD / 'jxl').rglob(name))
            if not matches: raise RuntimeError('Missing JXL dependency ' + name)
            archives.append(matches[0])
        bridge(codec, [*archives, PREFIX / 'lib/liblcms2.a'])
        notices(codec, ['jxl', 'highway', 'brotli', 'lcms'])
    elif codec == 'extra':
        # Deliberately no system delegates, modules, external XML, fonts or utilities.
        # PNG is needed only for PNG-compressed ICO entries, zlib for PSD.
        png_libraries()
        src = source('magick'); build = build_tree('magick', ['magick', 'png', 'zlib'])
        without = ('bzlib', 'zip', 'zstd', 'autotrace', 'dps', 'fftw', 'flif', 'fpx', 'djvu', 'fontconfig',
                   'freetype', 'raqm', 'gdi32', 'gslib', 'gvc', 'dmr', 'heic', 'jbig', 'jpeg', 'jxl',
                   'lcms', 'openjp2', 'lqr', 'lzma', 'openexr', 'pango', 'raw', 'rsvg', 'tiff',
                   'uhdr', 'webp', 'wmf', 'xml', 'x', 'perl', 'magick-plus-plus', 'utilities', 'modules')
        run([src / 'configure', '--prefix=' + str(PREFIX), '--libdir=' + str(PREFIX / 'lib'),
             '--disable-shared', '--enable-static', '--enable-pic', '--disable-openmp', '--disable-opencl',
             '--enable-zero-configuration', '--disable-installed', '--disable-hdri', '--disable-dpc',
             '--disable-docs', '--disable-deprecated', '--disable-cipher', '--disable-pipes',
             '--with-quantum-depth=16', '--with-png=yes', '--with-zlib=yes',
             'CPPFLAGS=-I' + str(PREFIX / 'include'), 'LDFLAGS=-L' + str(PREFIX / 'lib'),
             *['--without-' + name for name in without]], cwd=build)
        run(['make', '-j', args.jobs], cwd=build); run(['make', 'install'], cwd=build)
        bridge(codec, [PREFIX / 'lib/libMagickCore-7.Q16.a', PREFIX / 'lib/libpng16.a',
                      PREFIX / 'lib/libz.a', PREFIX / 'lib/liblcms2.a'],
               cflags=['-I' + str(PREFIX / 'include/ImageMagick-7'), '-DMAGICKCORE_QUANTUM_DEPTH=16', '-DMAGICKCORE_HDRI_ENABLE=0'])
        notices(codec, ['magick', 'png', 'zlib', 'lcms'])
    elif codec == 'resize':
        stb = source('stb')
        cflags = ['-I' + str(stb)]
        if args.platform == 'linux-x64-musl' or args.resize_avx2:
            cflags.append('-mavx2')
        bridge(codec, [], cflags=cflags)
        notices(codec, ['stb'])
    else: raise ValueError('Unknown codec: ' + codec)
