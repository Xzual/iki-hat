#!/bin/sh
set -eu
cd "$(dirname "$0")"
python3 assemble.py "${1:-/tmp/guestfs}" "${2:-/tmp/guestkernel/root}" "${3:-/tmp/linkagent}"
