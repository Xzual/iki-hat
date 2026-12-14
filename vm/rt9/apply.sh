#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Apply once to a fresh copy of Linux v6.12.117 or the matching UML tree.
set -eu
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
tree=${1:?pass Linux source directory}
dest=$tree/drivers/net/wireless/ralink/rt2x00
test -f "$dest/rt2800usb.c"
test ! -e "$dest/n14_rx.h"
patch -d "$tree" --batch --forward --fuzz=0 -p1 < "$here/n14.patch"
cp "$here/n14_rx.h" "$dest/n14_rx.h"
