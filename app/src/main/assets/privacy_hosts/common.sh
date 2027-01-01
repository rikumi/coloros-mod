#!/system/bin/sh
# Shared helpers for coloros_privacy_hosts

MODDIR="${MODDIR:-${0%/*}}"
PATH="/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/system/bin:/vendor/bin:$PATH"

MOD_HOSTS="$MODDIR/hosts"
RULES_FILE="$MODDIR/hosts.rules"
LOG_FILE="$MODDIR/status.log"

BEGIN_MARK="# BEGIN colorosmod_privacy_hosts"
END_MARK="# END colorosmod_privacy_hosts"
LEGACY_BEGIN_MARK="# BEGIN coloros_privacy_hosts"
LEGACY_END_MARK="# END coloros_privacy_hosts"

if [ -f /system/etc/hosts ]; then
  TARGET_HOSTS="/system/etc/hosts"
elif [ -f /etc/hosts ]; then
  TARGET_HOSTS="/etc/hosts"
else
  TARGET_HOSTS="/system/etc/hosts"
fi

log_msg() {
  printf '[%s] %s\n' "$(date '+%Y-%m-%d %H:%M:%S' 2>/dev/null || echo 'boot')" "$1" >> "$LOG_FILE"
}

is_mounted_here() {
  [ -f "$MOD_HOSTS" ] && [ -f "$TARGET_HOSTS" ] || return 1
  src_id=$(stat -c '%d:%i' "$MOD_HOSTS" 2>/dev/null)
  dst_id=$(stat -c '%d:%i' "$TARGET_HOSTS" 2>/dev/null)
  if [ -n "$src_id" ] && [ -n "$dst_id" ]; then
    [ "$src_id" = "$dst_id" ]
    return $?
  fi
  return 1
}

build_hosts_file() {
  tmp_base="$MODDIR/.hosts.base.tmp"
  tmp_rules="$MODDIR/.hosts.rules.tmp"
  tmp_out="$MODDIR/.hosts.out.tmp"

  : > "$tmp_base"
  : > "$tmp_rules"
  : > "$tmp_out"

  # Preserve existing hosts entries outside our managed block
  if [ -r "$TARGET_HOSTS" ]; then
    in_block=0
    while IFS= read -r line || [ -n "$line" ]; do
      case "$line" in
        "$BEGIN_MARK"*|"$LEGACY_BEGIN_MARK"*)
          in_block=1
          continue
          ;;
        "$END_MARK"*|"$LEGACY_END_MARK"*)
          in_block=0
          continue
          ;;
      esac
      [ "$in_block" -eq 1 ] && continue
      printf '%s\n' "$line" >> "$tmp_base"
    done < "$TARGET_HOSTS"
  fi

  # Ensure standard loopback entries exist
  if ! grep -Eq '^[[:space:]]*127\.0\.0\.1[[:space:]]+localhost([[:space:]]|$)' "$tmp_base" 2>/dev/null; then
    printf '127.0.0.1       localhost\n' >> "$tmp_out"
  fi
  if ! grep -Eq '^[[:space:]]*::1[[:space:]]+ip6-localhost([[:space:]]|$)' "$tmp_base" 2>/dev/null; then
    printf '::1             ip6-localhost\n' >> "$tmp_out"
  fi

  cat "$tmp_base" >> "$tmp_out"

  # Extract valid entries from hosts.rules (mksh-safe, no globbing)
  rule_count=0
  if [ -r "$RULES_FILE" ]; then
    set -f
    while IFS= read -r raw || [ -n "$raw" ]; do
      clean=$(printf '%s' "$raw" | tr -d '\r')
      # shellcheck disable=SC2086
      set -- $clean
      ip="${1:-}"
      host="${2:-}"
      case "$ip" in
        ''|'#'*) continue ;;
      esac
      case "$host" in
        ''|'#'*) continue ;;
      esac
      printf '%s %s\n' "$ip" "$host" >> "$tmp_rules"
      rule_count=$((rule_count + 1))
    done < "$RULES_FILE"
    set +f
  fi

  printf '\n%s\n' "$BEGIN_MARK" >> "$tmp_out"
  if [ -s "$tmp_rules" ]; then
    sort -u "$tmp_rules" >> "$tmp_out"
  fi
  printf '%s\n' "$END_MARK" >> "$tmp_out"

  # Update in-place to preserve inode when already bind-mounted
  if [ -f "$MOD_HOSTS" ]; then
    cat "$tmp_out" > "$MOD_HOSTS"
  else
    mv "$tmp_out" "$MOD_HOSTS"
  fi

  rm -f "$tmp_base" "$tmp_rules" "$tmp_out"

  chown 0:0 "$MOD_HOSTS" 2>/dev/null || true
  chmod 0644 "$MOD_HOSTS" 2>/dev/null || true
  chcon u:object_r:system_file:s0 "$MOD_HOSTS" 2>/dev/null || true

  ACTIVE_RULES=$(grep -c '^0\.0\.0\.0[[:space:]]' "$MOD_HOSTS" 2>/dev/null || echo "$rule_count")
}

apply_hosts() {
  stage="${1:-manual}"
  build_hosts_file

  if is_mounted_here; then
    log_msg "[$stage] Updated in-place ($ACTIVE_RULES rules active on $TARGET_HOSTS)."
    return 0
  fi

  if mount -o bind "$MOD_HOSTS" "$TARGET_HOSTS" 2>>"$LOG_FILE"; then
    log_msg "[$stage] Bind-mounted $MOD_HOSTS -> $TARGET_HOSTS ($ACTIVE_RULES rules)."
    return 0
  else
    log_msg "[$stage] ERROR: Failed to bind-mount $MOD_HOSTS -> $TARGET_HOSTS."
    return 1
  fi
}
