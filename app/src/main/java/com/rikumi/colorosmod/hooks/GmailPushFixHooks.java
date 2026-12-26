package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBoolCached;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SyncRequest;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;

import com.rikumi.colorosmod.XposedInit;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntPredicate;

/**
 * Restores Global-equivalent push notification reliability for Gmail on ColorOS CN:
 * <ol>
 *   <li>Exempts {@code com.google.android.gm} from cold-start broadcast and JobScheduler
 *       {@code bindService} ({@code bsfj}) interception in {@code OplusAppStartupManager}.</li>
 *   <li>Exempts Gmail from CN Hans component restrictions, broadcast proxying, 3-day whitelist
 *       eviction, and power-save whitelist demotion.</li>
 *   <li>Exempts Gmail jobs (including {@code SyncJobService}) from {@code OplusOSenseRestriction}.</li>
 *   <li>Prevents CN {@code onUidGone} ({@code reason=10020}) notification removal and
 *       {@code com.heytap.mcs} assistant interception for Gmail notifications.</li>
 *   <li>When toggled on, immediately unfreezes Gmail, dispatches a notification state broadcast to
 *       refresh Chime registration, and requests a Gmail sync to upload push registration state.</li>
 * </ol>
 */
public final class GmailPushFixHooks {
    public static final String KEY = "fix_gmail_push_enabled";

    static final String GMAIL_PACKAGE = "com.google.android.gm";
    static final String GMAIL_SYNC_AUTHORITY = "gmail-ls";
    static final String GOOGLE_ACCOUNT_TYPE = "com.google";

    // NotificationManagerService cancel reason for CN onUidGone process exit.
    static final int CANCEL_REASON_UID_GONE = 10020;
    // OplusHansRestriction.HANS_RESTRICTION_BLOCK_NET: keeps Global-style net check while
    // clearing Activity/Service/Provider/Broadcast/Alarm/Sync/Job/Binder restriction bits.
    static final int HANS_NET_ONLY_FLAG = 256;
    // Gmail SyncEngine FORCE_SYNC_CLIENT_CONFIGURATION sync_reason.
    static final int SYNC_REASON_FORCE_CLIENT_CONFIG = 6;

    private static final String ACTION_APP_BLOCK_STATE_CHANGED =
            "android.app.action.APP_BLOCK_STATE_CHANGED";
    private static final String EXTRA_BLOCKED_STATE =
            "android.app.extra.BLOCKED_STATE";
    private static final long SYNC_FOLLOWUP_DELAY_MS = 3000L;

    private static final String APP_STARTUP_MANAGER_CLASS =
            "com.android.server.am.OplusAppStartupManager";
    private static final String HANS_RESTRICTION_CLASS =
            "com.android.server.hans.OplusHansRestriction";
    private static final String HANS_SCENE_MANAGER_CLASS =
            "com.android.server.hans.scene.HansSceneManager";
    private static final String HANS_DB_CONFIG_CLASS =
            "com.android.server.hans.OplusHansDBConfig";
    private static final String PROXY_BROADCAST_CLASS =
            "com.android.server.am.OplusProxyBroadcast";
    private static final String OSENSE_RESTRICTION_CLASS =
            "com.android.server.job.restrictions.OplusOSenseRestriction";
    private static final String NMS_EXT_CLASS =
            "com.android.server.notification.OplusNotificationManagerServiceExtImpl";

    private static volatile boolean hooksInstalled;
    private static volatile ClassLoader systemClassLoader;
    private static volatile Boolean lastEnabled;
    private static volatile Object notProxyResultEnum;
    private static final AtomicBoolean recoveryRunning = new AtomicBoolean(false);

    private GmailPushFixHooks() {}

    static boolean isTargetPackage(String packageName) {
        return GMAIL_PACKAGE.equals(packageName);
    }

    static boolean shouldBypassStartupReceiver(boolean enabled, String packageName, String type) {
        if (!enabled || !isTargetPackage(packageName)) return false;
        return "startProcess".equals(type)
                || "handleSpecialBroadcast".equals(type)
                || "skipSpecialBroadcast".equals(type);
    }

    static boolean shouldBypassStartupService(boolean enabled, String packageName, String type) {
        if (!enabled || !isTargetPackage(packageName)) return false;
        return "bindService".equals(type) || "startService".equals(type);
    }

    static int hansRestrictionFlagOverride(boolean enabled, String packageName) {
        return (enabled && isTargetPackage(packageName)) ? HANS_NET_ONLY_FLAG : -1;
    }

    static boolean shouldKeepNotification(boolean enabled, String packageName, int reason) {
        return enabled && reason == CANCEL_REASON_UID_GONE && isTargetPackage(packageName);
    }

    static boolean shouldSuppressMcsForward(boolean enabled, String packageName) {
        return enabled && isTargetPackage(packageName);
    }

    static boolean shouldTriggerImmediateRecovery(Boolean previousEnabled, boolean currentEnabled) {
        return Boolean.FALSE.equals(previousEnabled) && currentEnabled;
    }

    static List<Object> filterOutGmailUids(List<?> input, IntPredicate isGmailUid) {
        if (input == null || input.isEmpty() || isGmailUid == null) return null;
        ArrayList<Object> filtered = null;
        for (int i = 0; i < input.size(); i++) {
            Object item = input.get(i);
            boolean match = (item instanceof Number) && isGmailUid.test(((Number) item).intValue());
            if (match) {
                if (filtered == null) {
                    filtered = new ArrayList<>(input.size() - 1);
                    for (int j = 0; j < i; j++) {
                        filtered.add(input.get(j));
                    }
                }
            } else if (filtered != null) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    public static synchronized void hook(ClassLoader loader) {
        if (loader == null) return;
        systemClassLoader = loader;
        if (hooksInstalled) return;

        boolean startupOk = hookAppStartupManager(loader);
        boolean hansRestrictionOk = hookHansRestriction(loader);
        boolean proxyBroadcastOk = hookProxyBroadcast(loader);
        boolean hansSceneOk = hookHansSceneManager(loader);
        boolean osenseOk = hookOsenseRestriction(loader);
        boolean notificationOk = hookNotificationExt(loader);

        hooksInstalled = startupOk || hansRestrictionOk || proxyBroadcastOk
                || hansSceneOk || osenseOk || notificationOk;
        if (hooksInstalled) {
            log("HOOK OK GmailPushFixHooks (startup=" + startupOk
                    + ", hansRestriction=" + hansRestrictionOk
                    + ", proxyBroadcast=" + proxyBroadcastOk
                    + ", hansScene=" + hansSceneOk
                    + ", osense=" + osenseOk
                    + ", notification=" + notificationOk + ")");
        }
    }

    public static void onSettingsChanged() {
        boolean enabled = isEnabled();
        Boolean previous = lastEnabled;
        if (previous != null && previous == enabled) return;
        lastEnabled = enabled;
        if (shouldTriggerImmediateRecovery(previous, enabled)) {
            scheduleImmediateRecovery(true);
        } else if (previous == null && enabled) {
            scheduleImmediateRecovery(false);
        }
    }

    private static boolean isEnabled() {
        return readBoolCached(KEY, false);
    }

    private static boolean hookAppStartupManager(ClassLoader loader) {
        boolean ok = false;
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(APP_STARTUP_MANAGER_CLASS, loader);
            if (cls == null) return false;

            XposedBridge.hookAllMethods(cls, "shouldPreventSendReceiver", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 5) return;
                    String type = param.args[4] instanceof String ? (String) param.args[4] : null;
                    String pkg = resolveBroadcastTargetPackage(param.args[1], param.args[2], param.args[3]);
                    if (shouldBypassStartupReceiver(true, pkg, type)) {
                        param.setResult(false);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "shouldPreventStartService", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 7) return;
                    String type = param.args[6] instanceof String ? (String) param.args[6] : null;
                    String pkg = resolveServiceTargetPackage(param.args[0], param.args[5]);
                    if (shouldBypassStartupService(true, pkg, type)) {
                        param.setResult(false);
                    }
                }
            });
            ok = true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks startup: " + error);
        }
        return ok;
    }

    private static boolean hookHansRestriction(ClassLoader loader) {
        boolean ok = false;
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(HANS_RESTRICTION_CLASS, loader);
            if (cls == null) return false;

            XposedBridge.hookAllMethods(cls, "getRestrictionFlagByRegion", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) return;
                    int override = hansRestrictionFlagOverride(isEnabled(), (String) param.args[0]);
                    if (override >= 0) {
                        param.setResult(override);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "isAllowedJob", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled()) return;
                    String pkg = findStringArg(param.args, 1);
                    if (isTargetPackage(pkg)) {
                        param.setResult(true);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "isAllowedAlarm", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled()) return;
                    String pkg = findStringArg(param.args, 2);
                    if (isTargetPackage(pkg)) {
                        param.setResult(true);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "isAllowedSync", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled()) return;
                    String pkg = findStringArg(param.args, 1);
                    if (isTargetPackage(pkg)) {
                        param.setResult(true);
                    }
                }
            });
            ok = true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks hansRestriction: " + error);
        }
        return ok;
    }

    private static boolean hookProxyBroadcast(ClassLoader loader) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(PROXY_BROADCAST_CLASS, loader);
            if (cls == null) return false;
            Object notProxy = resolveNotProxyEnum(loader);
            if (notProxy == null) return false;

            XposedBridge.hookAllMethods(cls, "shouldProxy", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null) return;
                    String pkg = findStringArg(param.args, 5);
                    if (!isTargetPackage(pkg) && param.args.length > 0 && param.args[0] instanceof Intent) {
                        pkg = resolveIntentPackage((Intent) param.args[0]);
                    }
                    if (isTargetPackage(pkg)) {
                        param.setResult(notProxy);
                    }
                }
            });
            return true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks proxyBroadcast: " + error);
            return false;
        }
    }

    private static boolean hookHansSceneManager(ClassLoader loader) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(HANS_SCENE_MANAGER_CLASS, loader);
            if (cls == null) return false;

            XposedBridge.hookAllMethods(cls, "removedUidFromWhitelistByUsage", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 2) return;
                    if (!Boolean.TRUE.equals(param.args[0])) return;
                    if (!(param.args[1] instanceof Number)) return;
                    int uid = ((Number) param.args[1]).intValue();
                    if (isGmailUid(loader, uid)) {
                        param.setResult(null);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "updateManagedMapForPowerSave", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 1) return;
                    if (!(param.args[0] instanceof List<?>)) return;
                    List<Object> filtered = filterOutGmailUids((List<?>) param.args[0],
                            uid -> isGmailUid(loader, uid));
                    if (filtered != null) {
                        param.args[0] = filtered;
                    }
                }
            });
            return true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks hansScene: " + error);
            return false;
        }
    }

    private static boolean hookOsenseRestriction(ClassLoader loader) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(OSENSE_RESTRICTION_CLASS, loader);
            if (cls == null) return false;

            XposedBridge.hookAllMethods(cls, "isJobRestricted", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 1 || param.args[0] == null) {
                        return;
                    }
                    String pkg = resolveJobSourcePackage(param.args[0]);
                    if (isTargetPackage(pkg)) {
                        param.setResult(false);
                    }
                }
            });
            return true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks osense: " + error);
            return false;
        }
    }

    private static boolean hookNotificationExt(ClassLoader loader) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(NMS_EXT_CLASS, loader);
            if (cls == null) return false;

            XposedBridge.hookAllMethods(cls, "shouldKeepNotifcationWhenForceStop", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 3) return;
                    if (!(param.args[2] instanceof Number)) return;
                    int reason = ((Number) param.args[2]).intValue();
                    String pkg = param.args[0] instanceof String ? (String) param.args[0] : null;
                    if (!isTargetPackage(pkg) && param.args[1] != null) {
                        pkg = resolveNotificationRecordPackage(param.args[1]);
                    }
                    if (shouldKeepNotification(true, pkg, reason)) {
                        param.setResult(true);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "isForwardToMcsAssistants", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 1) return;
                    if (!(param.args[0] instanceof StatusBarNotification)) return;
                    String pkg = ((StatusBarNotification) param.args[0]).getPackageName();
                    if (shouldSuppressMcsForward(true, pkg)) {
                        param.setResult(false);
                    }
                }
            });
            return true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks notification: " + error);
            return false;
        }
    }

    private static void scheduleImmediateRecovery(boolean fullRecovery) {
        ClassLoader loader = systemClassLoader;
        if (loader == null) return;
        if (!recoveryRunning.compareAndSet(false, true)) return;
        Thread worker = new Thread(() -> {
            try {
                runRecoveryOnBackground(loader, fullRecovery);
            } catch (Throwable error) {
                log("GmailPushFixHooks recovery failed: " + error);
            } finally {
                recoveryRunning.set(false);
            }
        }, "ColorOSMod-GmailPushRecovery");
        worker.setDaemon(true);
        worker.start();
    }

    private static void runRecoveryOnBackground(ClassLoader loader, boolean fullRecovery) {
        long ident = Binder.clearCallingIdentity();
        try {
            Context context = resolveSystemContext();
            if (context == null) {
                log("GmailPushFixHooks recovery skipped: system context unavailable");
                return;
            }
            int[] userIds = resolveUserIds(loader);
            List<UserAccountTarget> syncTargets = new ArrayList<>();

            for (int userId : userIds) {
                int gmailUid = resolveGmailUidForUser(userId);
                if (gmailUid < 0) continue;

                restoreHansStateForGmail(loader, gmailUid, fullRecovery);
                if (!fullRecovery) continue;

                dispatchNotificationStateBroadcast(context, userId, gmailUid);
                collectEnabledGmailAccounts(context, userId, syncTargets);
            }

            if (!fullRecovery || syncTargets.isEmpty()) {
                if (fullRecovery) {
                    log("GmailPushFixHooks recovery finished: no auto-sync Gmail accounts found");
                }
                return;
            }

            Object contentService = getContentService();
            if (contentService == null) {
                log("GmailPushFixHooks recovery skipped sync: IContentService unavailable");
                return;
            }

            // Step 1: trigger initialize sync so Gmail SyncAdapterImpl forces Chime registration.
            int initRequested = 0;
            for (UserAccountTarget target : syncTargets) {
                if (requestGmailSync(contentService, target.account, target.userId, true)) {
                    initRequested++;
                }
            }

            try {
                Thread.sleep(SYNC_FOLLOWUP_DELAY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }

            if (!isEnabled()) return;

            // Step 2: trigger expedited manual upload sync with FORCE_SYNC_CLIENT_CONFIGURATION
            // so BigTop executes a full BTD_SYNC_ITEMS sync carrying REGISTER_PUSH.
            int configRequested = 0;
            for (UserAccountTarget target : syncTargets) {
                if (requestGmailSync(contentService, target.account, target.userId, false)) {
                    configRequested++;
                }
            }
            log("GmailPushFixHooks immediate recovery completed: accounts=" + syncTargets.size()
                    + ", initSync=" + initRequested + ", configSync=" + configRequested);
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private static void restoreHansStateForGmail(ClassLoader loader, int gmailUid, boolean unfreeze) {
        try {
            Class<?> sceneCls = XposedHelpers.findClassIfExists(HANS_SCENE_MANAGER_CLASS, loader);
            if (sceneCls == null) return;
            Object hsm = XposedHelpers.callStaticMethod(sceneCls, "getInstance");
            if (hsm == null) return;
            try {
                XposedHelpers.callMethod(hsm, "removedUidFromWhitelistByUsage", false, gmailUid);
            } catch (Throwable ignored) {
            }
            if (unfreeze) {
                try {
                    XposedHelpers.callMethod(hsm, "unfreezeAndTransState",
                            gmailUid, "colorosmod_gmail_fix", GMAIL_PACKAGE);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable error) {
            log("GmailPushFixHooks restoreHansState failed: " + error);
        }
    }

    private static void dispatchNotificationStateBroadcast(Context context, int userId, int gmailUid) {
        try {
            boolean notificationsEnabled = isNotificationsEnabledForGmail(gmailUid);
            if (!notificationsEnabled) {
                log("GmailPushFixHooks skip APP_BLOCK_STATE_CHANGED for user " + userId
                        + ": notifications disabled by user");
                return;
            }
            Intent intent = new Intent(ACTION_APP_BLOCK_STATE_CHANGED)
                    .putExtra(EXTRA_BLOCKED_STATE, false)
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    .setPackage(GMAIL_PACKAGE);
            UserHandle userHandle = (UserHandle) XposedHelpers.callStaticMethod(
                    UserHandle.class, "of", userId);
            XposedHelpers.callMethod(context, "sendBroadcastAsUser", intent, userHandle, null);
        } catch (Throwable error) {
            log("GmailPushFixHooks dispatchNotificationStateBroadcast failed: " + error);
        }
    }

    private static boolean isNotificationsEnabledForGmail(int gmailUid) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) XposedHelpers.callStaticMethod(sm, "getService", "notification");
            if (binder == null) return true;
            Class<?> stub = Class.forName("android.app.INotificationManager$Stub");
            Object nm = XposedHelpers.callStaticMethod(stub, "asInterface", binder);
            if (nm == null) return true;
            Object enabled = XposedHelpers.callMethod(
                    nm, "areNotificationsEnabledForPackage", GMAIL_PACKAGE, gmailUid);
            return !(enabled instanceof Boolean) || (Boolean) enabled;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void collectEnabledGmailAccounts(
            Context context, int userId, List<UserAccountTarget> out) {
        try {
            Object contentService = getContentService();
            if (contentService == null) return;
            Object masterObj = XposedHelpers.callMethod(
                    contentService, "getMasterSyncAutomaticallyAsUser", userId);
            if (Boolean.FALSE.equals(masterObj)) return;

            Account[] accounts = getGoogleAccountsForUser(context, userId);
            if (accounts == null || accounts.length == 0) return;

            for (Account account : accounts) {
                if (account == null) continue;
                try {
                    Object autoObj = XposedHelpers.callMethod(
                            contentService, "getSyncAutomaticallyAsUser",
                            account, GMAIL_SYNC_AUTHORITY, userId);
                    if (Boolean.TRUE.equals(autoObj)) {
                        out.add(new UserAccountTarget(userId, account));
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable error) {
            log("GmailPushFixHooks collectEnabledGmailAccounts failed for user " + userId + ": " + error);
        }
    }

    private static Account[] getGoogleAccountsForUser(Context context, int userId) {
        try {
            AccountManager am = AccountManager.get(context);
            if (am == null) return null;
            try {
                UserHandle userHandle = (UserHandle) XposedHelpers.callStaticMethod(
                        UserHandle.class, "of", userId);
                Object res = XposedHelpers.callMethod(
                        am, "getAccountsByTypeAsUser", GOOGLE_ACCOUNT_TYPE, userHandle);
                if (res instanceof Account[]) return (Account[]) res;
            } catch (Throwable ignored) {
            }
            if (userId == 0) {
                return am.getAccountsByType(GOOGLE_ACCOUNT_TYPE);
            }
        } catch (Throwable error) {
            log("GmailPushFixHooks getGoogleAccountsForUser failed: " + error);
        }
        return null;
    }

    private static boolean requestGmailSync(
            Object contentService, Account account, int userId, boolean initializeOnly) {
        try {
            Bundle extras = new Bundle();
            if (initializeOnly) {
                extras.putBoolean(ContentResolver.SYNC_EXTRAS_INITIALIZE, true);
            } else {
                extras.putBoolean(ContentResolver.SYNC_EXTRAS_UPLOAD, true);
                extras.putInt("sync_reason", SYNC_REASON_FORCE_CLIENT_CONFIG);
            }
            SyncRequest request = new SyncRequest.Builder()
                    .setSyncAdapter(account, GMAIL_SYNC_AUTHORITY)
                    .syncOnce()
                    .setManual(true)
                    .setExpedited(true)
                    .setIgnoreBackoff(true)
                    .setExtras(extras)
                    .build();
            XposedHelpers.callMethod(contentService, "syncAsUser", request, userId, "android");
            return true;
        } catch (Throwable error) {
            log("GmailPushFixHooks requestGmailSync(init=" + initializeOnly + ") failed: " + error);
            return false;
        }
    }

    private static Object getContentService() {
        try {
            return XposedHelpers.callStaticMethod(ContentResolver.class, "getContentService");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Context resolveSystemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = XposedHelpers.callStaticMethod(at, "currentActivityThread");
            if (thread != null) {
                Object ctx = XposedHelpers.callMethod(thread, "getSystemContext");
                if (ctx instanceof Context) return (Context) ctx;
            }
        } catch (Throwable ignored) {
        }
        return XposedInit.sAppContext;
    }

    private static int[] resolveUserIds(ClassLoader loader) {
        try {
            Class<?> lsCls = XposedHelpers.findClassIfExists("com.android.server.LocalServices", loader);
            Class<?> umiCls = XposedHelpers.findClassIfExists(
                    "com.android.server.pm.UserManagerInternal", loader);
            if (lsCls != null && umiCls != null) {
                Object umi = XposedHelpers.callStaticMethod(lsCls, "getService", umiCls);
                if (umi != null) {
                    Object ids = XposedHelpers.callMethod(umi, "getUserIds");
                    if (ids instanceof int[] && ((int[]) ids).length > 0) {
                        return (int[]) ids;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return new int[]{0};
    }

    private static int resolveGmailUidForUser(int userId) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) XposedHelpers.callStaticMethod(sm, "getService", "package");
            if (binder == null) return -1;
            Class<?> stub = Class.forName("android.content.pm.IPackageManager$Stub");
            Object ipm = XposedHelpers.callStaticMethod(stub, "asInterface", binder);
            if (ipm == null) return -1;
            try {
                Object uid = XposedHelpers.callMethod(ipm, "getPackageUid", GMAIL_PACKAGE, 0L, userId);
                if (uid instanceof Number) return ((Number) uid).intValue();
            } catch (NoSuchMethodError e) {
                Object uid = XposedHelpers.callMethod(ipm, "getPackageUid", GMAIL_PACKAGE, 0, userId);
                if (uid instanceof Number) return ((Number) uid).intValue();
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static Object resolveNotProxyEnum(ClassLoader loader) {
        Object cached = notProxyResultEnum;
        if (cached != null) return cached;
        try {
            Class<?> enumCls = XposedHelpers.findClassIfExists(
                    PROXY_BROADCAST_CLASS + "$RESULT", loader);
            if (enumCls != null && enumCls.isEnum()) {
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object value = Enum.valueOf((Class<? extends Enum>) enumCls, "NOT_PROXY");
                notProxyResultEnum = value;
                return value;
            }
        } catch (Throwable error) {
            log("GmailPushFixHooks resolveNotProxyEnum failed: " + error);
        }
        return null;
    }

    private static boolean isGmailUid(ClassLoader loader, int uid) {
        if (uid < 10000) return false;
        try {
            Class<?> dbCls = XposedHelpers.findClassIfExists(HANS_DB_CONFIG_CLASS, loader);
            if (dbCls != null) {
                Object db = XposedHelpers.callStaticMethod(dbCls, "getInstance");
                if (db != null) {
                    Object hansPkg = XposedHelpers.callMethod(db, "getHansPackage", uid);
                    if (hansPkg != null) {
                        Object pkgName = XposedHelpers.callMethod(hansPkg, "getPkgName");
                        if (pkgName instanceof String) {
                            return isTargetPackage((String) pkgName);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Context ctx = resolveSystemContext();
            if (ctx != null) {
                PackageManager pm = ctx.getPackageManager();
                if (pm != null) {
                    String[] pkgs = pm.getPackagesForUid(uid);
                    if (pkgs != null) {
                        for (String pkg : pkgs) {
                            if (isTargetPackage(pkg)) return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String resolveBroadcastTargetPackage(
            Object broadcastRecord, Object resolveInfoObj, Object broadcastFilter) {
        if (resolveInfoObj instanceof ResolveInfo) {
            ActivityInfo ai = ((ResolveInfo) resolveInfoObj).activityInfo;
            if (ai != null) {
                if (ai.packageName != null) return ai.packageName;
                if (ai.applicationInfo != null && ai.applicationInfo.packageName != null) {
                    return ai.applicationInfo.packageName;
                }
            }
        }
        if (broadcastFilter != null) {
            try {
                Object pkg = XposedHelpers.getObjectField(broadcastFilter, "packageName");
                if (pkg instanceof String) return (String) pkg;
            } catch (Throwable ignored) {
            }
        }
        if (broadcastRecord != null) {
            try {
                Object intentObj = XposedHelpers.getObjectField(broadcastRecord, "intent");
                if (intentObj instanceof Intent) {
                    String pkg = resolveIntentPackage((Intent) intentObj);
                    if (pkg != null) return pkg;
                }
            } catch (Throwable ignored) {
            }
            try {
                Object compObj = XposedHelpers.getObjectField(broadcastRecord, "curComponent");
                if (compObj instanceof ComponentName) {
                    return ((ComponentName) compObj).getPackageName();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String resolveServiceTargetPackage(Object serviceRecord, Object intentObj) {
        if (serviceRecord != null) {
            try {
                Object appInfoObj = XposedHelpers.getObjectField(serviceRecord, "appInfo");
                if (appInfoObj instanceof ApplicationInfo) {
                    ApplicationInfo ai = (ApplicationInfo) appInfoObj;
                    if (ai.packageName != null) return ai.packageName;
                }
            } catch (Throwable ignored) {
            }
            try {
                Object pkg = XposedHelpers.getObjectField(serviceRecord, "packageName");
                if (pkg instanceof String) return (String) pkg;
            } catch (Throwable ignored) {
            }
        }
        if (intentObj instanceof Intent) {
            return resolveIntentPackage((Intent) intentObj);
        }
        return null;
    }

    private static String resolveIntentPackage(Intent intent) {
        if (intent == null) return null;
        String pkg = intent.getPackage();
        if (pkg != null) return pkg;
        ComponentName cn = intent.getComponent();
        return cn != null ? cn.getPackageName() : null;
    }

    private static String resolveJobSourcePackage(Object jobStatus) {
        try {
            Object pkg = XposedHelpers.callMethod(jobStatus, "getSourcePackageName");
            if (pkg instanceof String) return (String) pkg;
        } catch (Throwable ignored) {
        }
        try {
            Object cn = XposedHelpers.callMethod(jobStatus, "getServiceComponent");
            if (cn instanceof ComponentName) return ((ComponentName) cn).getPackageName();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String resolveNotificationRecordPackage(Object notificationRecord) {
        try {
            Object sbn = XposedHelpers.callMethod(notificationRecord, "getSbn");
            if (sbn instanceof StatusBarNotification) {
                return ((StatusBarNotification) sbn).getPackageName();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String findStringArg(Object[] args, int index) {
        if (args == null || index < 0 || index >= args.length) return null;
        return args[index] instanceof String ? (String) args[index] : null;
    }

    private static final class UserAccountTarget {
        final int userId;
        final Account account;

        UserAccountTarget(int userId, Account account) {
            this.userId = userId;
            this.account = account;
        }
    }
}
