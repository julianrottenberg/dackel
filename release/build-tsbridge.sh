#!/bin/bash
# Builds tsbridge for Android: one libgojni.so per ABI and the Java classes that call it.
# It needs the tools of release/toolchain.lock and no network.
#
#   release/build-tsbridge.sh <out> [--tstest]
#
# writes <out>/jni/<abi>/libgojni.so and <out>/java/. With --tstest the library has the test
# switches that no release may have (SetTestControlURL).
#
# `gomobile bind` cannot do this: it makes a module of its own and looks for modules on the
# network. gobind, the generator behind it, and `go build` work from vendor/.
set -euo pipefail

[ $# -eq 1 ] || { [ $# -eq 2 ] && [ "$2" = --tstest ]; } || { echo "usage: $0 <out> [--tstest]" >&2; exit 2; }
mkdir -p "$1"
out=$(cd "$1" && pwd)
cd "$(dirname "$0")/../tsbridge"

tags=$(cat omit-tags.txt)
[ $# -eq 1 ] || tags=tstest,$tags
tailscale=$(sed -n 's/^# tailscale\.com v//p' vendor/modules.txt)
clang=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin

export GOFLAGS="-mod=vendor -trimpath -buildvcs=false" GOPROXY=off GOTOOLCHAIN=local

generated=$PWD/gobind # the generated package imports this module, so it has to lie inside it
tool=$(mktemp -d)
trap 'rm -rf "$generated" "$tool"' EXIT
rm -rf "$generated" "$out/jni" "$out/java"
CGO_ENABLED=0 go build -o "$tool/gobind" golang.org/x/mobile/cmd/gobind
GOOS=android GOARCH=arm64 CGO_ENABLED=1 CC=$clang/aarch64-linux-android35-clang \
  "$tool/gobind" -lang=go,java -tags "$tags" -javapkg nod.client -outdir "$generated" nodandroid/tsbridge

build() { # <GOARCH> <NDK target> <ABI>
  GOOS=android GOARCH=$1 CGO_ENABLED=1 CC=$clang/$2-linux-android35-clang CXX=$clang/$2-linux-android35-clang++ \
    go build -tags "$tags" -buildmode=c-shared \
    -ldflags="-buildid= -s -w -X tailscale.com/version.longStamp=$tailscale -X tailscale.com/version.shortStamp=$tailscale -extldflags=-Wl,-soname=libgojni.so,-z,max-page-size=16384" \
    -o "$out/jni/$3/libgojni.so" ./gobind/src/gobind
  rm "$out/jni/$3/libgojni.h" # for C callers, of which there are none
}
build arm64 aarch64 arm64-v8a
build amd64 x86_64 x86_64
mv "$generated/java" "$out/java"
find "$out/java" -type f ! -name '*.java' -delete
cd "$out" && find jni java -type f | LC_ALL=C sort | xargs sha256sum
