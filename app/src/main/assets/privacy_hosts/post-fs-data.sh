#!/system/bin/sh
MODDIR="${0%/*}"
. "$MODDIR/common.sh"
apply_hosts "post-fs-data"
