#!/system/bin/sh
MODDIR="${0%/*}"
. "$MODDIR/common.sh"
sleep 5
apply_hosts "service"
