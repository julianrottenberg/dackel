"""Fails when a library that ships in the APK is not named in the licence notices.

Gradle's side is the release runtime classpath of the app's lockfile, by group. Go's side is the
module list Go wrote into the built tailnet library, which is what was really linked, unlike
go.mod. So build the app first.
"""
import pathlib
import re
import sys

NOTICES = "app/src/main/res/raw/third_party_notices.txt"


def shipped(root):
    names = {"Go standard library"}
    for line in (root / "app/gradle.lockfile").read_text().splitlines():
        coordinates, _, used_by = line.partition("=")
        parts = coordinates.split(":")
        # A bill of materials only fixes versions and puts no code in the APK.
        if len(parts) == 3 and not parts[1].endswith("-bom") and "releaseRuntimeClasspath" in used_by.split(","):
            names.add(parts[0])
    libraries = sorted(root.glob("bridge/build/tsbridge/jni/*/libgojni.so"))
    if not libraries:
        sys.exit("No built libgojni.so under bridge/build. Build the app first.")
    for library in libraries:
        found = re.findall(rb"\ndep\t([^\t\n]+)\t", library.read_bytes())
        if not found:
            sys.exit(f"{library} carries no module list")
        names.update(name.decode() for name in found)
    return names


def missing(root):
    named = {line.strip() for line in (root / NOTICES).read_text().splitlines()}
    return sorted(shipped(root) - named)


if __name__ == "__main__":
    gone = missing(pathlib.Path(__file__).resolve().parent.parent)
    if gone:
        sys.exit("Not named in " + NOTICES + ":\n" + "\n".join(gone))
    print("Every shipped library is named in " + NOTICES)
