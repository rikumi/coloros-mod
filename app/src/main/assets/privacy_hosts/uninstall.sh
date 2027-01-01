#!/system/bin/sh
MODDIR="${0%/*}"
. "$MODDIR/common.sh"

if is_mounted_here; then
  umount "$TARGET_HOSTS" 2>/dev/null || umount -l "$TARGET_HOSTS" 2>/dev/null || true
fi
