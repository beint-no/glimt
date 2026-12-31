#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.15"
# dependencies = []
# ///

"""Verify that a build tree is kept only while the sources it was built from are unchanged."""
from pathlib import Path
import tempfile
import unittest
from source_hash import fresh_tree


class FreshTreeTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.tree = Path(temporary.name) / 'build/avif'

    def build(self, **sources):
        """Return whether output from an earlier build was still there, then leave some."""
        output = fresh_tree(self.tree, sources) / 'libdav1d.a'
        kept = output.exists()
        output.write_text('built')
        return kept

    def test_keeps_output_while_sources_are_unchanged(self):
        self.assertFalse(self.build(avif='a', dav1d='1'))
        self.assertTrue(self.build(dav1d='1', avif='a'))

    def test_discards_output_when_any_source_changes(self):
        self.build(avif='a', dav1d='1')
        self.assertFalse(self.build(avif='a', dav1d='2'))
        self.assertFalse(self.build(avif='a', dav1d='2', yuv='y'))
        self.assertTrue(self.build(avif='a', dav1d='2', yuv='y'))

    def test_discards_a_tree_of_unknown_origin(self):
        self.tree.mkdir(parents=True)
        (self.tree / 'libdav1d.a').write_text('unknown')
        self.assertFalse(self.build(avif='a'))


if __name__ == '__main__':
    unittest.main()
