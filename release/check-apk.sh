#!/bin/bash
# Checks a release APK: the Tailscale library is there for the two ABIs of SUP-2's builds and
# for no other, it has exactly the build tags of omit-tags.txt (the test switches would be one
# more), all its code comes from the run of R8 that wrote the mapping, nothing of an
# early test app got in, and its files, its manifest and the XML files that the manifest names are those
# of apk-contents.txt.
#
#   release/check-apk.sh <apk> <R8's mapping.txt of the same build>
set -euo pipefail

fail() { echo "check-apk.sh: $*" >&2; exit 1; }
[ $# -eq 2 ] || { echo "usage: $0 <apk> <mapping.txt>" >&2; exit 2; }
wanted=$(cat "$(dirname "$0")/../tsbridge/omit-tags.txt")
[[ ,$wanted, != *,tstest,* ]] || fail "omit-tags.txt turns the test switches on"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
apk=$work/apk
unzip -q "$1" -d "$apk"

abis=$(cd "$apk/lib" && echo *)
[ "$abis" = "arm64-v8a x86_64" ] || fail "ABIs: $abis"
for abi in $abis; do
  library=$apk/lib/$abi/libgojni.so
  [ -f "$library" ] || fail "no libgojni.so for $abi"
  tags=$(go version -m "$library" | sed -n 's/^\tbuild\t-tags=//p')
  [ "$tags" = "$wanted" ] || fail "$abi: the library was built with the tags '$tags'"
done

map=$(sed -n 's/^# pg_map_id: //p' "$2")
[ -n "$map" ] || fail "$2 has no map id"
codes=0
while read -r -d '' file; do
  [ "$(head -c 3 "$file" | tr -d '\0')" = dex ] || continue # Dalvik code, whatever its name is
  codes=$((codes + 1))
  grep -a -q "~~R8{[^}]*\"pg-map-id\":\"$map\"" "$file" || fail "${file#"$apk/"} is not from the run of R8 that wrote $2"
  ! grep -a -q 'Lnod/spike/' "$file" || fail "${file#"$apk/"} has classes of the spike app"
done < <(find "$apk" -type f -print0)
[ "$codes" -gt 0 ] || fail "no code"
grep -q '^nod\.client\.MainActivity -> ' "$2" || fail "$2 is not the mapping of this app"
! grep -E '^nod\.spike\.' "$2" || fail "classes of the spike app"

# The files, the manifest, and the XML files that it names (network security, backup), without
# what changes by itself: line numbers, versions, and the numbers and file names of resources.
aapt2=$(ls -d "$ANDROID_HOME"/build-tools/*/aapt2)
"$aapt2" dump resources "$1" > "$work/resources.txt"
sed -n 's/^ *resource \(0x[0-9a-f]*\) \(.*\)/s|@\1\\>|@\2|/p' "$work/resources.txt" > "$work/names.sed"
tree() {
  "$aapt2" dump xmltree --file "$2" "$1" | sed -f "$work/names.sed" |
    sed -E 's|http://schemas.android.com/apk/res/android:|android:|; s/ \((line=[0-9]+|Raw: .*)\)//; /:version(Code|Name)\(/d'
}
contents() {
  (cd "$apk" && find . -type f ! -path './res/*' ! -path './META-INF/*' | LC_ALL=C sort)
  tree "$1" AndroidManifest.xml | tee "$work/manifest.txt"
  sed -n 's/.*=\(@xml\/.*\)/\1/p' "$work/manifest.txt" | LC_ALL=C sort -u | while read -r name; do
    echo "$name"
    awk -v name="${name#@}" '$1 == "resource" { on = $3 == name } on && /type=XML$/ { print $(NF - 1) }' "$work/resources.txt" |
      while read -r file; do tree "$1" "$file"; done
  done
}
contents "$1" > "$work/contents.txt"
diff -u "$(dirname "$0")/apk-contents.txt" "$work/contents.txt" ||
  fail "other contents than in apk-contents.txt (-). If that is wanted, take over the lines with +"
echo "$1: $(stat -c %s "$1") bytes, ABIs $abis"
