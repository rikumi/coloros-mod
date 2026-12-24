package com.rikumi.colorosmod

import android.content.Context
import android.util.Log
import com.rikumi.colorosmod.hooks.DeviceRightsHooks
import java.util.concurrent.TimeUnit

/**
 * Automatically installs / starts or stops / removes the USBHide enhance module
 * (/dev/socket/adbd relocation guard) when "对应用隐藏开发者及有线/无线调试状态" is toggled.
 *
 * Instead of deleting /dev/socket/adbd (which breaks system_server's AdbDebuggingManager
 * and tears down wireless debugging with "port unavailable"), this relocates the socket into
 * a system-only (0700 system:system) directory that DeviceRightsHooks redirects system_server to.
 */
internal object UsbDebugEnhanceManager {
    private const val MODULE_ID = "colorosmod_usbhide_enhance"
    private const val MODULE_DIR = "/data/adb/modules/$MODULE_ID"
    private const val FALLBACK_DIR = "/data/adb/$MODULE_ID"

    private const val MODULE_PROP = """id=colorosmod_usbhide_enhance
name=ColorOS Mod USBHide Enhance
version=1.1
versionCode=2
author=ColorOS Mod
description=Relocate /dev/socket/adbd into a system-only directory when developer and USB/wireless debugging hiding is enabled in ColorOS Mod.
"""

    private const val SERVICE_SH = """#!/system/bin/sh

SOCK=/dev/socket/adbd
WATCH=${'$'}{SOCK%/*}
PRIV_DIR=/dev/socket/.adbd_priv
PRIV_SOCK=${'$'}PRIV_DIR/adbd

HERE=${'$'}{0%/*}
PIDF=${'$'}HERE/adbd.pid
SELF=${'$'}0

lsposed_active() {
    [ -d /data/adb/modules/zygisk_lsposed ] || return 1
    [ ! -f /data/adb/modules/zygisk_lsposed/disable ] || return 1
    [ ! -f /data/adb/modules/zygisk_lsposed/remove ] || return 1
    return 0
}

restore_sock() {
    if [ -S "${'$'}PRIV_SOCK" ] && [ ! -e "${'$'}SOCK" ]; then
        mv -f "${'$'}PRIV_SOCK" "${'$'}SOCK" 2>/dev/null || true
    fi
    rmdir "${'$'}PRIV_DIR" 2>/dev/null || true
}

hide_sock() {
    if ! lsposed_active; then
        restore_sock
        return 0
    fi
    [ -S "${'$'}SOCK" ] || return 0
    mkdir -p "${'$'}PRIV_DIR" 2>/dev/null || return 1
    chown system:system "${'$'}PRIV_DIR" 2>/dev/null || true
    chmod 0700 "${'$'}PRIV_DIR" 2>/dev/null || true
    chcon u:object_r:socket_device:s0 "${'$'}PRIV_DIR" 2>/dev/null || true
    mv -f "${'$'}SOCK" "${'$'}PRIV_SOCK" 2>/dev/null || return 1
    return 0
}

if [ ${'$'}# -ge 2 ]; then
    P=${'$'}2
    [ ${'$'}# -ge 3 ] && P=${'$'}2/${'$'}3
    [ "${'$'}{P##*/}" = adbd ] && hide_sock
    exit 0
fi

alive() {
    P=${'$'}(cat "${'$'}PIDF" 2>/dev/null)
    [ -n "${'$'}P" ] && [ -d "/proc/${'$'}P" ] || return 1
    case "${'$'}(tr '\000' ' ' < "/proc/${'$'}P/cmdline" 2>/dev/null)" in
        *inotifyd*colorosmod_usbhide_enhance/service.sh*) return 0 ;;
    esac
    return 1
}

if ! lsposed_active; then
    restore_sock
    exit 0
fi

alive && { hide_sock; exit 0; }

chmod 700 "${'$'}SELF" 2>/dev/null
hide_sock

if [ -x "${'$'}SELF" ] && command -v inotifyd >/dev/null 2>&1; then
    inotifyd "${'$'}SELF" "${'$'}WATCH:c" </dev/null >/dev/null 2>&1 &
    echo ${'$'}! > "${'$'}PIDF"
fi

exit 0
"""

    private const val UNINSTALL_SH = """#!/system/bin/sh
HERE=${'$'}{0%/*}
PIDF=${'$'}HERE/adbd.pid
P=${'$'}(cat "${'$'}PIDF" 2>/dev/null)
if [ -n "${'$'}P" ] && [ -d "/proc/${'$'}P" ]; then
    case "${'$'}(tr '\000' ' ' < "/proc/${'$'}P/cmdline" 2>/dev/null)" in
        *inotifyd*colorosmod_usbhide_enhance/service.sh*) kill "${'$'}P" 2>/dev/null ;;
    esac
fi
if [ -S /dev/socket/.adbd_priv/adbd ] && [ ! -e /dev/socket/adbd ]; then
    mv -f /dev/socket/.adbd_priv/adbd /dev/socket/adbd 2>/dev/null || true
fi
rmdir /dev/socket/.adbd_priv 2>/dev/null || true
exit 0
"""

    @Synchronized
    fun sync(context: Context, enabled: Boolean) {
        val script = if (enabled) buildEnableScript() else buildDisableScript()
        try {
            val process = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
            try {
                process.waitFor(15, TimeUnit.SECONDS)
            } finally {
                process.destroy()
            }
        } catch (t: Throwable) {
            Log.e("UsbDebugEnhance", "sync($enabled) failed", t)
        }
    }

    fun ensure(context: Context) {
        val enabled = context.settingsPrefs().getBoolean(DeviceRightsHooks.KEY_HIDE_DEV_USB_DEBUG, false)
        if (enabled) sync(context, true)
    }

    private fun buildEnableScript(): String = """
        if [ -d /data/adb/modules ]; then
            TARGET="$MODULE_DIR"
            OLD="$FALLBACK_DIR"
        else
            TARGET="$FALLBACK_DIR"
            OLD="$MODULE_DIR"
        fi
        for DIR in "${'$'}OLD" "${'$'}TARGET"; do
            if [ -f "${'$'}DIR/adbd.pid" ]; then
                P=${'$'}(cat "${'$'}DIR/adbd.pid" 2>/dev/null)
                if [ -n "${'$'}P" ] && [ -d "/proc/${'$'}P" ]; then
                    case "${'$'}(tr '\000' ' ' < "/proc/${'$'}P/cmdline" 2>/dev/null)" in
                        *inotifyd*colorosmod_usbhide_enhance/service.sh*) kill "${'$'}P" 2>/dev/null ;;
                    esac
                fi
                rm -f "${'$'}DIR/adbd.pid" 2>/dev/null
            fi
        done
        if [ -d "${'$'}OLD" ]; then
            rm -rf "${'$'}OLD" 2>/dev/null
        fi
        mkdir -p "${'$'}TARGET" || exit 1
        cat <<'EOF_PROP' > "${'$'}TARGET/module.prop"
$MODULE_PROP
EOF_PROP
        cat <<'EOF_SVC' > "${'$'}TARGET/service.sh"
$SERVICE_SH
EOF_SVC
        cat <<'EOF_UNINST' > "${'$'}TARGET/uninstall.sh"
$UNINSTALL_SH
EOF_UNINST
        chmod 700 "${'$'}TARGET/service.sh" "${'$'}TARGET/uninstall.sh" 2>/dev/null
        rm -f "${'$'}TARGET/disable" "${'$'}TARGET/remove" 2>/dev/null
        sh "${'$'}TARGET/service.sh"
    """.trimIndent()

    private fun buildDisableScript(): String = """
        for TARGET in "$MODULE_DIR" "$FALLBACK_DIR"; do
            if [ -f "${'$'}TARGET/adbd.pid" ]; then
                P=${'$'}(cat "${'$'}TARGET/adbd.pid" 2>/dev/null)
                if [ -n "${'$'}P" ] && [ -d "/proc/${'$'}P" ]; then
                    case "${'$'}(tr '\000' ' ' < "/proc/${'$'}P/cmdline" 2>/dev/null)" in
                        *inotifyd*colorosmod_usbhide_enhance/service.sh*) kill "${'$'}P" 2>/dev/null ;;
                    esac
                fi
            fi
            rm -rf "${'$'}TARGET" 2>/dev/null
        done
        if [ -S /dev/socket/.adbd_priv/adbd ] && [ ! -e /dev/socket/adbd ]; then
            mv -f /dev/socket/.adbd_priv/adbd /dev/socket/adbd 2>/dev/null || true
        fi
        rmdir /dev/socket/.adbd_priv 2>/dev/null || true
        exit 0
    """.trimIndent()
}
