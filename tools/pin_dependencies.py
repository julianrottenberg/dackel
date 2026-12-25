"""Pins every file that Gradle downloads to its SHA-256, in gradle/verification-metadata.xml.

A signature says who made a file, not which file it is: without a checksum, a repository could
hand out an older release under the name of the new one. Gradle checks both where it has both.

    python3 -I tools/pin_dependencies.py <Gradle home>           writes the checksums
    python3 -I tools/pin_dependencies.py --check <Gradle home>   exits 1 if a file has none

The Gradle home has to come from `./gradlew fetch` with an empty one: a file that is not in it
loses its entry. A checksum that is there already never changes. If one differs, take the
entry out by hand once you know why.
"""

import hashlib
import pathlib
import sys
import xml.etree.ElementTree as ElementTree
from xml.sax.saxutils import quoteattr

METADATA = pathlib.Path(__file__).resolve().parent.parent / "gradle/verification-metadata.xml"
NAMESPACE = "{https://schema.gradle.org/dependency-verification}"


def cached(home):
    """(group, name, version, file name) -> SHA-256 of every file in the cache."""
    files = {}
    for path in sorted((home / "caches/modules-2/files-2.1").glob("*/*/*/*/*")):
        if path.suffix == ".asc":
            continue
        *module, _, name = path.parts[-5:]
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        if files.setdefault((*module, name), digest) != digest:
            sys.exit(f"two different files in the cache: {path}")
    if not files:
        sys.exit(f"no downloads in {home}")
    return files


def listed(text):
    """(group, name, version, file name) -> the checks of that file, as (tag, attributes)."""
    files = {}
    for component in ElementTree.fromstring(text).iter(NAMESPACE + "component"):
        for artifact in component:
            key = (*(component.get(a) for a in ("group", "name", "version")), artifact.get("name"))
            files[key] = [(check.tag.removeprefix(NAMESPACE), dict(check.attrib)) for check in artifact]
    return files


def pinned(files, checks):
    """The new checks of every file in the cache."""
    out = {}
    for key, digest in files.items():
        old = checks.get(key, [])
        known = {attributes["value"] for tag, attributes in old if tag == "sha256"}
        if known - {digest}:
            sys.exit(f"{':'.join(key)} is {digest}, the list says {', '.join(known)}")
        out[key] = old if known else [*old, ("sha256", {"value": digest})]
    return out


def render(checks):
    lines, last = [], None
    for key, entries in sorted(checks.items()):
        *component, name = key
        if component != last:
            if last:
                lines.append("      </component>")
            lines.append("      <component group={} name={} version={}>".format(*map(quoteattr, component)))
            last = component
        lines.append(f"         <artifact name={quoteattr(name)}>")
        for tag, attributes in entries:
            lines.append(f"            <{tag} " + " ".join(f"{k}={quoteattr(v)}" for k, v in attributes.items()) + "/>")
        lines.append("         </artifact>")
    return "\n".join([*lines, "      </component>"]) + "\n"


def main(arguments, metadata=METADATA):
    check = arguments[:1] == ["--check"]
    if len(arguments) != 1 + check:
        sys.exit(__doc__)
    files = cached(pathlib.Path(arguments[-1]))
    text = metadata.read_text()
    checks = listed(text)
    new = pinned(files, checks)
    if check:
        missing = [key for key in new if new[key] != checks.get(key)]
        for key in missing:
            print("no checksum:", ":".join(key))
        print(f"{len(new) - len(missing)} of {len(new)} files have a checksum")
        return bool(missing)
    head, rest = text.split("   <components>\n")
    metadata.write_text(f"{head}   <components>\n{render(new)}   </components>\n{rest.split('   </components>' + chr(10))[1]}")
    print(f"{len(new)} files")
    return False


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
