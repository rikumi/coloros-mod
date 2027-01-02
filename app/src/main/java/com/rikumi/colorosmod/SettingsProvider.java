package com.rikumi.colorosmod;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

public class SettingsProvider extends ContentProvider {
    private final ChargingInputReader chargingInputReader = new ChargingInputReader();
    public static final String AUTHORITY = "com.rikumi.colorosmod.settings";
    public static final String PREF_NAME = "settings";
    public static final String PREF_BATTERY_PROTECTED_PROHIBIT_PKGS =
            "battery_opt_protected_prohibit_pkgs";
    public static final String BATTERY_PROHIBIT_PREFIX = "battery_opt_prohibit_pkg_";
    public static final String METHOD_RECORD_BATTERY_PROHIBIT = "record_battery_prohibit_state";
    public static final String EXTRA_PROHIBIT = "prohibit";
    // 一次性取回全部设置的特殊键, 供被 hook 进程后台预热(见 XposedInit#startSettingsLoader)。
    public static final String KEY_ALL = "__all__";

    public static final Uri NOTIFY_URI = Uri.parse("content://" + AUTHORITY + "/" + KEY_ALL);

    public static void notifySettingsChanged(Context context) {
        context.getContentResolver().notifyChange(NOTIFY_URI, null);
        RemoteSettingsSync.scheduleSync(context);
    }

    @Override
    public boolean onCreate() {
        if (getContext() != null) HomeControlsTileSettings.sync(getContext());
        if (getContext() != null) {
            Context context = getContext().getApplicationContext();
            FontFailureLog.initialize(context);
            RemoteSettingsSync.ensureRegistered(context);
            new Thread(() -> WifiBssidMigration.migrate(context), "wifi-autojoin-migration").start();
            new Thread(() -> SystemFontMounts.INSTANCE.resume(context), "font-mount-recovery").start();
        }
        return true;
    }

    public static java.util.Map<String, Integer> readCurrentSnapshot(Context context) {
        if (context == null) return null;
        try {
            Context de = context.createDeviceProtectedStorageContext();
            SharedPreferences preferences = (de != null ? de : context)
                    .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            migrateAppDensityPrefs(context, preferences);
            migrateNotificationIconPrefs(context, preferences);
            migrateKeyguardClockSpacing(context, preferences);
            migrateLauncherIconFontSize(context, preferences);
            migrateLauncherFolderCornerRadius(context, preferences);
            HiddenLauncherApps.migrate(context, preferences);
            return buildSnapshot(preferences);
        } catch (Throwable t) {
            return null;
        }
    }

    public static java.util.Map<String, Integer> buildSnapshot(SharedPreferences sp) {
        java.util.Map<String, Integer> out = new java.util.HashMap<>();
        if (sp == null) return out;
        java.util.Map<String, ?> all = sp.getAll();
        for (java.util.Map.Entry<String, ?> e : all.entrySet()) {
            Integer v = intValue(e.getValue());
            if (v != null) out.put(e.getKey(), v);
        }
        Object components = all.get(HiddenLauncherApps.COMPONENTS);
        if (components instanceof java.util.Set<?>) {
            for (Object component : (java.util.Set<?>) components) {
                if (component instanceof String) {
                    out.put(HiddenLauncherApps.PREFIX + component, 1);
                }
            }
        }
        Object navigationPackages = all.get(AppNavigationSettings.PACKAGES);
        if (navigationPackages instanceof java.util.Set<?>) {
            out.put(AppNavigationSettings.CONFIGURED, 1);
            for (Object pkg : (java.util.Set<?>) navigationPackages) {
                if (pkg instanceof String) out.put(AppNavigationSettings.PREFIX + pkg, 1);
            }
        }
        Object rootEnvPackages = all.get(RootEnvironmentApps.PACKAGES);
        if (rootEnvPackages instanceof java.util.Set<?>) {
            for (Object pkg : (java.util.Set<?>) rootEnvPackages) {
                if (pkg instanceof String) out.put(RootEnvironmentApps.PREFIX + pkg, 1);
            }
        }
        if (sp.getBoolean(SystemFontMounts.ENABLED, false)) {
            Object fontPackages = all.get(SystemFontMounts.PACKAGES);
            if (fontPackages instanceof java.util.Set<?>) {
                out.put(SystemFontMounts.PACKAGES_CONFIGURED, 1);
                for (Object pkg : (java.util.Set<?>) fontPackages) {
                    if (pkg instanceof String) out.put(SystemFontMounts.PACKAGE_PREFIX + pkg, 1);
                }
            }
        }
        if (sp.getBoolean(com.rikumi.colorosmod.hooks.BatteryBlacklistHooks.KEY, false)) {
            Object prohibitPackages = all.get(PREF_BATTERY_PROTECTED_PROHIBIT_PKGS);
            if (prohibitPackages instanceof java.util.Set<?>) {
                for (Object pkg : (java.util.Set<?>) prohibitPackages) {
                    if (pkg instanceof String && !((String) pkg).isEmpty()) {
                        out.put(BATTERY_PROHIBIT_PREFIX + pkg, 1);
                    }
                }
            }
        }
        return out;
    }

    private SharedPreferences prefs() {
        Context ctx = getContext();
        if (ctx == null) return null;
        Context de = ctx.createDeviceProtectedStorageContext();
        SharedPreferences preferences = (de != null ? de : ctx).getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        migrateAppDensityPrefs(ctx, preferences);
        migrateNotificationIconPrefs(ctx, preferences);
        migrateKeyguardClockSpacing(ctx, preferences);
        migrateLauncherIconFontSize(ctx, preferences);
        migrateLauncherFolderCornerRadius(ctx, preferences);
        HiddenLauncherApps.migrate(ctx, preferences);
        return preferences;
    }

    public static void migrateAppDensityPrefs(Context context, SharedPreferences preferences) {
        synchronized (preferences) {
            String key = "system_apps_follow_system_dpi";
            if (preferences.contains(key)) return;
            if (!preferences.contains("store_follow_system_dpi")
                    && !preferences.contains("health_follow_system_dpi")) return;
            boolean enabled = preferences.getBoolean("store_follow_system_dpi", false)
                    || preferences.getBoolean("health_follow_system_dpi", false);
            if (preferences.edit().putBoolean(key, enabled)
                    .remove("store_follow_system_dpi").remove("health_follow_system_dpi").commit()) {
                notifySettingsChanged(context);
            }
        }
    }

    // Split the former shared icon behavior once, preserving an explicit panel choice.
    // Persist false even on a fresh install so a later master toggle cannot trigger migration.
    public static void migrateNotificationIconPrefs(Context context, SharedPreferences preferences) {
        synchronized (preferences) {
            String panelKey = "notification_center_monochrome_icons_enabled";
            String statusBarKey = "statusbar_monochrome_notification_icons_enabled";
            if (!preferences.contains(panelKey)
                    && preferences.edit().putBoolean(panelKey,
                            preferences.getBoolean(statusBarKey, false)).commit()) {
                notifySettingsChanged(context);
            }
        }
    }

    public static void migrateLauncherIconFontSize(Context context, SharedPreferences preferences) {
        synchronized (preferences) {
            String oldKey = "launcher_icon_font_size_sp";
            String key = "launcher_icon_font_size_sp_tenths";
            if (preferences.contains(key) || !preferences.contains(oldKey)) return;
            int value = Math.max(80, Math.min(160, preferences.getInt(oldKey, 11) * 10));
            if (preferences.edit().putInt(key, value).commit()) notifySettingsChanged(context);
        }
    }

    public static void migrateLauncherFolderCornerRadius(Context context, SharedPreferences preferences) {
        synchronized (preferences) {
            String oldKey = "launcher_folder_corner_radius_dp";
            String key = "launcher_folder_corner_radius_percent";
            String migrated = "launcher_folder_corner_radius_migrated_v2";
            if (preferences.getBoolean(migrated, false)) return;
            SharedPreferences.Editor editor = preferences.edit().putBoolean(migrated, true);
            if (preferences.contains(oldKey)) {
                int oldValue = preferences.getInt(oldKey, 12);
                int previous = (int) Math.max(0L, Math.min(50L, oldValue * 2L));
                // Correct an unchanged result from the earlier migration, preserving custom percentages.
                if (!preferences.contains(key) || preferences.getInt(key, 16) == previous) {
                    int value = (int) Math.max(0L, Math.min(50L, Math.round(oldValue * (4d / 3d))));
                    editor.putInt(key, value);
                }
            }
            if (editor.commit()) notifySettingsChanged(context);
        }
    }

    public static void migrateKeyguardClockSpacing(Context context, SharedPreferences preferences) {
        synchronized (preferences) {
            String migrated = "keyguard_clock_spacing_shifted_v1";
            if (preferences.getBoolean(migrated, false)) return;
            SharedPreferences.Editor editor = preferences.edit().putBoolean(migrated, true);
            String key = "keyguard_clock_spacing";
            if (preferences.contains(key)) editor.putInt(key, preferences.getInt(key, -4) + 4);
            if (editor.commit()) notifySettingsChanged(context);
        }
    }

    @Override
    public android.os.Bundle call(String method, String arg, android.os.Bundle extras) {
        if (ChargingInfo.METHOD.equals(method)) {
            Context context = getContext();
            if (context == null) return null;
            int uid = android.os.Binder.getCallingUid();
            boolean allowed = uid == android.os.Process.myUid();
            try { allowed |= uid == context.getPackageManager().getPackageUid("com.android.systemui", 0); }
            catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
            if (!allowed) throw new SecurityException("Only SystemUI may read charging input");
            android.os.Bundle result = new android.os.Bundle();
            SharedPreferences preferences = prefs();
            int mode = preferences == null ? 0 : preferences.getInt(ChargingInfoHooks.KEY, 0);
            if (ChargingInfo.enabled(mode)) {
                long identity = android.os.Binder.clearCallingIdentity();
                try {
                    result.putString("sample_micro", chargingInputReader.read(mode == ChargingInfo.POWER_PROTOCOL));
                    if (mode == ChargingInfo.POWER_PROTOCOL) result.putString("protocol", chargingInputReader.protocol());
                    result.putString("status", chargingInputReader.status());
                } finally { android.os.Binder.restoreCallingIdentity(identity); }
            }
            return result;
        }
        if (METHOD_RECORD_BATTERY_PROHIBIT.equals(method)) {
            Context context = getContext();
            if (context == null) return null;
            int uid = android.os.Binder.getCallingUid();
            boolean allowed = uid == android.os.Process.myUid()
                    || uid == android.os.Process.SYSTEM_UID;
            if (!allowed) {
                try {
                    allowed = uid == context.getPackageManager()
                            .getPackageUid("com.oplus.battery", 0);
                } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
            }
            if (!allowed) {
                throw new SecurityException("Only com.oplus.battery may record prohibit state");
            }
            String pkg = arg != null ? arg.trim() : "";
            if (pkg.isEmpty() || !pkg.matches("^[A-Za-z0-9._-]+$")) {
                return new android.os.Bundle();
            }
            boolean prohibit = extras != null && extras.getBoolean(EXTRA_PROHIBIT, false);
            SharedPreferences preferences = prefs();
            if (preferences != null) {
                synchronized (preferences) {
                    java.util.Set<String> existing = preferences.getStringSet(
                            PREF_BATTERY_PROTECTED_PROHIBIT_PKGS, null);
                    java.util.Set<String> updated = existing != null
                            ? new java.util.HashSet<>(existing)
                            : new java.util.HashSet<>();
                    boolean changed = prohibit ? updated.add(pkg) : updated.remove(pkg);
                    if (changed && preferences.edit()
                            .putStringSet(PREF_BATTERY_PROTECTED_PROHIBIT_PKGS, updated)
                            .commit()) {
                        long identity = android.os.Binder.clearCallingIdentity();
                        try {
                            notifySettingsChanged(context);
                        } finally {
                            android.os.Binder.restoreCallingIdentity(identity);
                        }
                    }
                }
            }
            return new android.os.Bundle();
        }
        if (SystemFontMounts.METHOD_ENSURE.equals(method)) {
            Context context = getContext();
            if (context == null) return null;
            int uid = android.os.Binder.getCallingUid();
            if (uid != android.os.Process.SYSTEM_UID && uid != android.os.Process.myUid()) {
                throw new SecurityException("Only system_server may trigger font mount ensure");
            }
            long identity = android.os.Binder.clearCallingIdentity();
            try {
                SystemFontMounts.INSTANCE.scheduleEnsure(context.getApplicationContext());
            } finally {
                android.os.Binder.restoreCallingIdentity(identity);
            }
            return new android.os.Bundle();
        }
        if (!FolderGridSettings.NATIVE_GRID.equals(method))
            return super.call(method, arg, extras);
        Context context = getContext();
        if (context == null) return null;
        String[] callers = context.getPackageManager().getPackagesForUid(android.os.Binder.getCallingUid());
        if (callers == null || !java.util.Arrays.asList(callers).contains("com.android.launcher"))
            throw new SecurityException("Launcher lifecycle calls require Launcher UID");
        if (extras != null) FolderGridSettings.recordNative(context,
                extras.getInt(FolderGridSettings.ROWS), extras.getInt(FolderGridSettings.COLUMNS));
        return new android.os.Bundle();
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.item/setting";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        try {
            String key = uri.getLastPathSegment();
            if (key == null) return null;
            SharedPreferences sp = prefs();
            if (sp == null) return null;
            java.util.Map<String, ?> all = sp.getAll();
            if (KEY_ALL.equals(key)) {
                MatrixCursor all2 = new MatrixCursor(new String[]{"k", "v"});
                for (java.util.Map.Entry<String, Integer> e : buildSnapshot(sp).entrySet()) {
                    all2.addRow(new Object[]{e.getKey(), e.getValue()});
                }
                return all2;
            }
            Integer val = intValue(all.get(key));
            if (val == null) return new MatrixCursor(new String[]{"v"});
            MatrixCursor c = new MatrixCursor(new String[]{"v"});
            c.addRow(new Object[]{val});
            return c;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Integer intValue(Object raw) {
        if (raw instanceof Boolean) return ((Boolean) raw) ? 1 : 0;
        if (raw instanceof Number) return ((Number) raw).intValue();
        return null;
    }
}
