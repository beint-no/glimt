"""Source identity: canonical Gitiles archive hashes, and build trees tied to their sources."""
import hashlib
import json
import shutil
import tarfile


def tree_hash(archive):
    # Read compressed content in archive order, then sort only the small hash
    # records. Seeking to alphabetically sorted members can decompress the same
    # gzip data repeatedly. Keep the existing canonical digest format unchanged.
    entries = []
    with tarfile.open(archive, mode='r|*') as tar:
        for item in tar:
            if not (item.isfile() or item.isdir() or item.issym() or item.islnk()):
                raise RuntimeError('Unexpected source archive member')
            digest = None
            if item.isfile():
                with tar.extractfile(item) as stream:
                    content = hashlib.sha256()
                    while block := stream.read(1 << 20):
                        content.update(block)
                    digest = content.hexdigest()
            entries.append([item.name, item.type.decode('ascii'), item.mode, item.linkname, digest])
    entries.sort(key=lambda entry: entry[0])
    return hashlib.sha256(json.dumps(entries, separators=(',', ':')).encode()).hexdigest()


def fresh_tree(tree, sources):
    # Build tools compare timestamps, and extracted sources keep the older times
    # from their archives, so a tree cannot notice that its sources were replaced.
    stamp = tree / '.glimt-sources.json'
    expected = json.dumps(sources, sort_keys=True)
    if not stamp.is_file() or stamp.read_text() != expected:
        if tree.exists(): shutil.rmtree(tree)
        tree.mkdir(parents=True)
        stamp.write_text(expected)
    return tree
