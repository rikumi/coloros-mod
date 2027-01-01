#!/system/bin/sh
MODDIR="${0%/*}"
. "$MODDIR/common.sh"
apply_hosts "late-load"
