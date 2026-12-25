import pathlib
import tempfile
import unittest

import check_notices as notices

LOCKFILE = """# This is a Gradle generated file for dependency locking.
androidx.activity:activity:1.0=releaseRuntimeClasspath
org.example:compiler:1.0=kotlinCompilerClasspath
org.example:shipped:2.0=debugRuntimeClasspath,releaseRuntimeClasspath
org.example:versions-bom:2.0=releaseRuntimeClasspath
empty=androidTestImplementation
"""

LIBRARY = (b"\x7fELF junk\x00path\tgobind\nmod\tgobind\t(devel)\t\n"
           b"dep\texample.org/linked\tv1.2.0\th1:AAAA=\ndep\ttailscale.com\tv1.0.0\th1:BBBB=\n\x00junk")


class CheckNoticesTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = pathlib.Path(folder.name)
        self.write("app/gradle.lockfile", LOCKFILE.encode())
        self.write("bridge/build/tsbridge/jni/arm64-v8a/libgojni.so", LIBRARY)

    def write(self, name, content):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)

    def missing(self, *named):
        self.write(notices.NOTICES, "\n".join(named).encode())
        return notices.missing(self.root)

    def test_everything_named_is_enough(self):
        self.assertEqual([], self.missing(
            "androidx.activity", "org.example", "example.org/linked", "tailscale.com", "Go standard library"))

    def test_each_shipped_part_has_to_be_named_on_a_line_of_its_own(self):
        self.assertEqual(
            ["Go standard library", "androidx.activity", "example.org/linked", "org.example", "tailscale.com"],
            self.missing("Notices mention androidx.activity and tailscale.com in passing"))

    def test_without_a_built_library_nothing_is_claimed(self):
        (self.root / "bridge/build/tsbridge/jni/arm64-v8a/libgojni.so").unlink()
        with self.assertRaises(SystemExit):
            self.missing("androidx.activity")


if __name__ == "__main__":
    unittest.main()
