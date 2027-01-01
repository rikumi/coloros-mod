#!/system/bin/sh
MODDIR="${0%/*}"
. "$MODDIR/common.sh"

echo "Reloading ColorOS Privacy & Telemetry hosts rules..."
if apply_hosts "action"; then
  echo "Status: ACTIVE"
  echo "Target: $TARGET_HOSTS"
  echo "Blocked entries (0.0.0.0): $ACTIVE_RULES"
  echo "Rules file: $RULES_FILE"
else
  echo "Status: FAILED (check $LOG_FILE)"
  exit 1
fi
