import hashlib
import pathlib
import tempfile
import unittest

import pin_dependencies as pins

METADATA = """<?xml version="1.0" encoding="UTF-8"?>
<verification-metadata xmlns="https://schema.gradle.org/dependency-verification">
   <configuration/>
   <components>
      <component group="org.example" name="lib" version="1">
         <artifact name="lib-1.pom">
            <pgp value="AB"/>
         </artifact>
      </component>
      <component group="org.example" name="old" version="0">
         <artifact name="old-0.jar">
            <sha256 value="00" reason="Artifact is not signed"/>
         </artifact>
      </component>
   </components>
</verification-metadata>
"""


class PinDependenciesTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.home = pathlib.Path(folder.name)
        self.metadata = self.home / "metadata.xml"
        self.metadata.write_text(METADATA)
        self.download("lib-1.pom", b"pom")
        self.download("lib-1.jar", b"jar")
        self.download("lib-1.jar.asc", b"signature")

    def download(self, name, content, folder="aa"):
        path = self.home / "caches/modules-2/files-2.1/org.example/lib/1" / folder / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)

    def run_main(self, *arguments):
        return pins.main([*arguments, str(self.home)], self.metadata)

    def test_pins_what_is_there_and_drops_the_rest(self):
        self.assertTrue(self.run_main("--check"))
        self.assertEqual(METADATA, self.metadata.read_text())
        self.assertFalse(self.run_main())
        checks = pins.listed(self.metadata.read_text())
        self.assertEqual(
            {
                ("org.example", "lib", "1", "lib-1.jar"): [("sha256", {"value": hashlib.sha256(b"jar").hexdigest()})],
                ("org.example", "lib", "1", "lib-1.pom"): [
                    ("pgp", {"value": "AB"}),
                    ("sha256", {"value": hashlib.sha256(b"pom").hexdigest()}),
                ],
            },
            checks,
        )
        self.assertFalse(self.run_main("--check"))
        before = self.metadata.read_text()
        self.run_main()
        self.assertEqual(before, self.metadata.read_text())

    def test_never_changes_a_checksum(self):
        self.run_main()
        before = self.metadata.read_text()
        self.download("lib-1.jar", b"other")
        for arguments in ([], ["--check"]):
            with self.assertRaisesRegex(SystemExit, "lib-1.jar is .*, the list says"):
                self.run_main(*arguments)
        self.assertEqual(before, self.metadata.read_text())

    def test_refuses_a_cache_with_two_versions_of_a_file(self):
        self.download("lib-1.jar", b"other", folder="bb")
        with self.assertRaisesRegex(SystemExit, "two different files"):
            self.run_main()


if __name__ == "__main__":
    unittest.main()
