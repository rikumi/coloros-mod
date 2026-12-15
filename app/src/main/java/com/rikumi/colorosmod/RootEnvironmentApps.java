package com.rikumi.colorosmod;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.os.Bundle;
import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;

public final class RootEnvironmentApps {
    public static final String ENABLED = "hide_root_env_apps_enabled";
    public static final String PACKAGES = "hide_root_env_app_packages";
    public static final String PREFIX = "hide_root_env_app:";

    private static final Set<String> KNOWN_PACKAGES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "me.weishu.kernelsu",
            "me.weishu.kernelsu.debug",
            "com.rifsxd.ksunext",
            "com.sukisu.ultra",
            "com.ghostlock.app",
            "com.kpgc.timerroot",
            "moe.shizuku.privileged.api",
            "rikka.shizuku.manager",
            "bin.mt.plus",
            "bin.mt.plus.canary"
    )));

    private static final String SHIZUKU_API_PERMISSION = "moe.shizuku.manager.permission.API_V23";
    private static final String SHIZUKU_MANAGER_PERMISSION = "moe.shizuku.manager.permission.MANAGER";

    private RootEnvironmentApps() {}

    @SuppressWarnings("deprecation")
    public static Set<String> detectDefaultPackages(Context context) {
        Set<String> result = new HashSet<>();
        result.add(context.getPackageName());

        PackageManager pm = context.getPackageManager();
        int flags = PackageManager.GET_META_DATA
                | PackageManager.GET_PERMISSIONS
                | PackageManager.GET_PROVIDERS
                | PackageManager.MATCH_UNINSTALLED_PACKAGES;
        Set<String> inspected = new HashSet<>();
        List<PackageInfo> installed = Collections.emptyList();
        try {
            installed = pm.getInstalledPackages(flags);
        } catch (RuntimeException ignored) {
        }
        for (PackageInfo pkgInfo : installed) {
            if (pkgInfo == null || pkgInfo.packageName == null) continue;
            inspected.add(pkgInfo.packageName);
            if (shouldIncludeByDefault(pkgInfo, context.getPackageName())) {
                result.add(pkgInfo.packageName);
            }
        }

        for (String known : KNOWN_PACKAGES) {
            if (inspected.contains(known) || result.contains(known)) continue;
            try {
                PackageInfo info = pm.getPackageInfo(known, PackageManager.MATCH_UNINSTALLED_PACKAGES);
                if (info != null && hasInstalledApk(info.applicationInfo)) {
                    result.add(known);
                }
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            }
        }
        return result;
    }

    private static boolean shouldIncludeByDefault(PackageInfo pkgInfo, String selfPackage) {
        String pkg = pkgInfo.packageName;
        ApplicationInfo app = pkgInfo.applicationInfo;
        if (pkg == null || app == null) return false;
        if (pkg.equals(selfPackage)) return true;
        if (!hasInstalledApk(app)) return false;

        if (KNOWN_PACKAGES.contains(pkg)) return true;

        boolean isPureSystem = (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && (app.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;

        // 1. Shizuku providers
        if (pkgInfo.permissions != null) {
            for (PermissionInfo perm : pkgInfo.permissions) {
                if (perm == null || perm.name == null) continue;
                if (SHIZUKU_API_PERMISSION.equals(perm.name) || SHIZUKU_MANAGER_PERMISSION.equals(perm.name)) {
                    return true;
                }
            }
        }

        if (isPureSystem) return false;

        // 2. Apps using Shizuku
        if (pkgInfo.requestedPermissions != null) {
            for (String perm : pkgInfo.requestedPermissions) {
                if (SHIZUKU_API_PERMISSION.equals(perm)) return true;
            }
        }
        if (pkgInfo.providers != null) {
            for (ProviderInfo provider : pkgInfo.providers) {
                if (provider != null && provider.name != null && provider.name.endsWith("ShizukuProvider")) {
                    return true;
                }
            }
        }

        // 3. LSPosed / Xposed modules
        return isXposedModule(app);
    }

    private static boolean hasInstalledApk(ApplicationInfo app) {
        if (app == null) return false;
        if ((app.flags & ApplicationInfo.FLAG_INSTALLED) != 0) return true;
        return app.sourceDir != null && new File(app.sourceDir).isFile();
    }

    private static boolean isXposedModule(ApplicationInfo info) {
        Bundle meta = info.metaData;
        if (meta != null) {
            Object marker = meta.get("xposedmodule");
            if (Boolean.TRUE.equals(marker)
                    || (marker instanceof Number && ((Number) marker).intValue() == 1)
                    || (marker != null && "true".equalsIgnoreCase(marker.toString()))) {
                return true;
            }
            if (meta.containsKey("xposeddescription") || meta.containsKey("xposedminversion")) {
                return true;
            }
        }
        if (info.sourceDir == null) return false;
        try (ZipFile apk = new ZipFile(info.sourceDir)) {
            return apk.getEntry("META-INF/xposed/module.prop") != null
                    || apk.getEntry("assets/xposed_init") != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static synchronized boolean addDefaultPackages(Context context, SharedPreferences prefs) {
        Set<String> defaults = detectDefaultPackages(context);
        if (defaults.isEmpty()) return false;
        Set<String> current = new HashSet<>(prefs.getStringSet(PACKAGES, Collections.emptySet()));
        boolean changed = false;
        for (String pkg : defaults) {
            changed = current.add(pkg) || changed;
        }
        if (changed) {
            prefs.edit().putStringSet(PACKAGES, current).commit();
        }
        return changed;
    }

    public static synchronized Set<String> ensureInitialized(Context context, SharedPreferences prefs) {
        if (prefs.contains(PACKAGES)) {
            return new HashSet<>(prefs.getStringSet(PACKAGES, Collections.emptySet()));
        }
        Set<String> defaults = detectDefaultPackages(context);
        prefs.edit().putStringSet(PACKAGES, defaults).commit();
        return defaults;
    }
}
