#!/bin/sh
# Fetches the pinned Nod source into <directory> and checks that it is the commit
# the design was written against, or with --used the commit the app is used with.
# Nothing from it is run here.
#
#   tools/fetch-nod.sh [--used] <directory>
set -eu

. "$(dirname "$0")/nod-version"
URL=https://github.com/n8n-io/nod.git

if [ "${1:-}" = --used ]; then TAG=$USED_TAG COMMIT=$USED_COMMIT; shift; fi
[ $# -eq 1 ] || { echo "usage: $0 [--used] <directory>" >&2; exit 2; }
[ ! -e "$1" ] || { echo "$1 exists already" >&2; exit 1; }

git init -q "$1"
git -C "$1" fetch -q --depth 1 "$URL" "refs/tags/$TAG"
got=$(git -C "$1" rev-parse 'FETCH_HEAD^{commit}')
if [ "$got" != "$COMMIT" ]; then
  echo "$TAG is $got, not the pinned $COMMIT" >&2
  exit 1
fi
git -C "$1" -c advice.detachedHead=false checkout -q "$got"
echo "Nod $TAG ($COMMIT) in $1"
