#!/bin/sh
# Installs the pinned build tools of release/toolchain.lock (docs/app/rules.md, SUP-2):
# the JDK, Go, and the Android SDK with its NDK. release/Containerfile runs it, and CI
# runs it in a job on the same base image, so both get the same tools.
#
#   release/install-toolchain.sh <directory> [<tool>...]
#
# Without tool names it installs every line of the lock file.
#
# TOOLCHAIN_FILES may name a directory that already holds the downloads, by the last part
# of their URL. They are checked like a fresh download.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
[ $# -ge 1 ] || { echo "usage: $0 <directory> [<tool>...]" >&2; exit 2; }
prefix=$1
shift
sdk=$prefix/android-sdk
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

mkdir -p "$prefix" "$sdk/platforms" "$sdk/build-tools" "$sdk/ndk" "$sdk/cmdline-tools"

# fetch <SHA-256> <URL>: leaves the checked file in $work/file
fetch() {
  have=${TOOLCHAIN_FILES:-/nonexistent}/${2##*/}
  if [ -f "$have" ]; then
    cp "$have" "$work/file"
  else
    # A connection that went quiet counts as failed after a minute, so that curl tries again.
    curl -fsSL --proto '=https' --retry 5 --retry-connrefused --speed-limit 1000 --speed-time 60 \
      -o "$work/file" "$2"
  fi
  echo "$1  $work/file" | sha256sum -c --quiet -
}

# unpack <target>: the archive's single top folder becomes <target>, which must not exist:
# mv would put it inside an older copy, and that one would stay in use.
unpack() {
  [ ! -e "$1" ] || { echo "$1 exists already" >&2; exit 1; }
  mkdir "$work/x"
  case $(head -c 2 "$work/file") in
    PK) unzip -q "$work/file" -d "$work/x" ;;
    *) tar -xzf "$work/file" -C "$work/x" --no-same-owner ;;
  esac
  [ "$(ls "$work/x" | wc -l)" -eq 1 ] || { echo "$1: the archive has more than one top folder" >&2; exit 1; }
  mv "$work/x"/* "$1"
  rmdir "$work/x"
  rm "$work/file"
}

grep -v '^#' "$here/toolchain.lock" > "$work/list"
if [ $# -gt 0 ]; then
  : > "$work/wanted"
  for tool; do
    grep "^$tool " "$work/list" >> "$work/wanted" || { echo "$tool: not in toolchain.lock" >&2; exit 1; }
  done
  mv "$work/wanted" "$work/list"
fi
while read -r name version sha url; do
  fetch "$sha" "$url"
  case $name in
    jdk | go) unpack "$prefix/$name" ;;
    platform)
      api=${version%_r*}
      unpack "$sdk/platforms/android-$api"
      # sdkmanager adds this file. Without it AGP does not know the folder for a platform.
      cat > "$sdk/platforms/android-$api/package.xml" <<END
<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<r:repository xmlns:r="http://schemas.android.com/repository/android/common/02" xmlns:p="http://schemas.android.com/sdk/android/repo/repository2/03" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
<localPackage path="platforms;android-$api"><type-details xsi:type="p:platformDetailsType"><api-level>$api</api-level><base-extension>true</base-extension><layoutlib api="15"/></type-details><revision><major>${version#*_r}</major></revision><display-name>Android SDK Platform $api</display-name></localPackage>
</r:repository>
END
      ;;
    build-tools) unpack "$sdk/build-tools/$version" ;;
    ndk) unpack "$sdk/ndk/$version" ;;
    cmdline-tools) unpack "$sdk/cmdline-tools/latest" ;;
    platform-tools) unpack "$sdk/platform-tools" ;;
    *) echo "$name: no rule for it" >&2; exit 1 ;;
  esac
  echo "$name $version"
done < "$work/list"
