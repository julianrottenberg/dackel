#!/bin/bash
# Builds a tool that only CI runs, at the version and with the sum in ci-tools.lock, and puts
# it into /usr/local/bin. It needs Go and the network.
#
#   release/install-ci-tool.sh <module> <package inside it>
set -euo pipefail

read -r _ version sum < <(grep "^$1 " "$(dirname "$0")/ci-tools.lock")
cd "$(mktemp -d)"
export GOFLAGS=
go mod download -json "$1@$version" | grep -F "\"Sum\": \"$sum\""
GOBIN=/usr/local/bin go install "$1/$2@$version"
