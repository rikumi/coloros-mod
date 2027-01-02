package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.SETTINGS_AUTHORITY;
import static com.rikumi.colorosmod.XposedInit.attachAppContextAndRefresh;
import static com.rikumi.colorosmod.XposedInit.getProtectedBatteryProhibitPackages;
import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBool;
import static com.rikumi.colorosmod.XposedInit.readBoolCached;

import android.app.Activity;
import android.app.AppOpsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Xml;

import com.rikumi.colorosmod.SettingsProvider;
import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlSerializer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Unlocks power-control blacklist restrictions in com.oplus.battery so any app can be
 * configured to prohibit background activity in battery optimization settings, and prevents
 * ColorOS boot/background cleanup paths (including hardcoded com.tencent.mm resets in Battery.apk)
 * from rolling user-prohibited apps back to intelligent background control:
 * <ol>
 *   <li>Strips entries from sys_hide_prohibit_app_list.xml (preserving original &lt;version&gt;)
 *       and power_control_white_list via OplusSettings.readConfig, and self-heals missing
 *       user-protected entries in allow_prohibit_app.xml (e.g. after an unrooted temporary-root
 *       reboot window).</li>
 *   <li>Bypasses EnhancedConfirmationManager RUN_IN_BACKGROUND restrictions,
 *       OplusWhiteListManager#getGlobalWhiteList(), and OplusDevicepolicyManager hidden lists.</li>
 *   <li>Forces power_limit_category and background/intelligent/prohibit mark preferences to stay
 *       visible, enabled, and selectable for app entries in PowerControlActivity, while recording
 *       explicit user prohibit/unprohibit choices via SettingsProvider.</li>
 *   <li>Protects user-prohibited packages from automatic resets across Utils#writeAllowProhibit
 *       (allow_prohibit_app.xml), AppOpsManager#setMode (OP_RUN_IN_BACKGROUND /
 *       OP_RUN_ANY_IN_BACKGROUND), and RemoteGuardElfService policy transactions.</li>
 * </ol>
 */
public final class BatteryBlacklistHooks {
    public static final String KEY = "battery_opt_unlock_power_control_blacklist_enabled";

    private static final String HIDE_PROHIBIT_XML = "sys_hide_prohibit_app_list.xml";
    private static final String ALLOW_PROHIBIT_XML = "allow_prohibit_app.xml";
    private static final String POWER_CONTROL_WL = "power_control_white_list";
    private static final String ECM_RUN_IN_BACKGROUND = "com.oplus.permission.RUN_IN_BACKGROUND";
    private static final String POLICY_HIDDEN_POWER_SAVING = "POWER_SAVING_HIDDEN_PACKAGE";
    private static final String ACTION_REMOTE_GUARD_ELF = "com.oplus.athena.RemoteGuardElfService";
    private static final String GUARD_ELF_DESCRIPTOR =
            "com.oplus.athena.policy.battery.IRemoteGuardElfInterface";
    private static final int DEFAULT_GUARD_ELF_TXN_POLICY_CHANGE = 8;
    private static final int GUARD_ELF_POLICY_PROHIBIT = 2;
    private static final int OP_RUN_IN_BACKGROUND = 63;
    private static final int OP_RUN_ANY_IN_BACKGROUND = 70;
    private static final int APPOPS_MODE_ALLOWED = 0;
    private static final int APPOPS_MODE_IGNORED = 1;
    private static final long USER_UNPROHIBIT_WINDOW_MS = 10_000L;
    private static final Pattern VERSION_PATTERN = Pattern.compile("<version>\\s*(-?\\d+)\\s*</version>");

    private static final String KEY_POWER_LIMIT_CATEGORY = "power_limit_category";
    private static final String KEY_BACKGROUND_SWITCH = "background_act_switch";
    private static final String KEY_INTELLIGENT_SWITCH = "intelligent_act_switch";
    private static final String KEY_PROHIBIT_SWITCH = "prohibit_act_switch";

    private static volatile ClassLoader sHookedClassLoader;
    private static volatile Method sWriteAllowProhibitMethod;
    private static volatile IBinder sRemoteGuardElfBinder;
    private static volatile int sGuardElfPolicyChangeCode = DEFAULT_GUARD_ELF_TXN_POLICY_CHANGE;
    private static final AtomicBoolean sSelfHealInFlight = new AtomicBoolean(false);
    private static final ThreadLocal<Boolean> sInSelfHealWrite = new ThreadLocal<>();

    private static final Object ACTIVITY_LOCK = new Object();
    private static final WeakHashMap<Activity, String> sPowerControlActivityPkgs =
            new WeakHashMap<>();

    private static final Object CONN_LOCK = new Object();
    private static final WeakHashMap<ServiceConnection, ServiceConnection> sWrappedConnections =
            new WeakHashMap<>();

    private static final Set<String> sLocalProtectedProhibit = ConcurrentHashMap.newKeySet();
    private static final Set<String> sLocalUnprohibited = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<String, Long> sUserUnprohibitedAtMs =
            new ConcurrentHashMap<>();

    private BatteryBlacklistHooks() {}

    public static boolean isEnabled() {
        if (isMainThread()) {
            return readBoolCached(KEY, false);
        }
        return readBool(KEY, false);
    }

    public static void hook(XC_LoadPackage.LoadPackageParam lp) {
        ClassLoader cl = lp.classLoader;
        if (cl == null) return;
        synchronized (BatteryBlacklistHooks.class) {
            if (sHookedClassLoader == cl) return;
            sHookedClassLoader = cl;
        }
        hookOplusSettingsReadConfig(cl);
        hookAllowProhibitWriter(cl);
        hookAppOpsResetGuard(cl);
        hookRemoteGuardElfBind(cl);
        hookEnhancedConfirmation(cl);
        hookOplusWhiteList(cl);
        hookDevicePolicyHiddenList(cl);
        hookPowerControlUi(cl);
    }

    public static void cleanupForHotReload() {
        synchronized (BatteryBlacklistHooks.class) {
            sHookedClassLoader = null;
        }
        sWriteAllowProhibitMethod = null;
        sRemoteGuardElfBinder = null;
        sSelfHealInFlight.set(false);
        synchronized (ACTIVITY_LOCK) {
            sPowerControlActivityPkgs.clear();
        }
        synchronized (CONN_LOCK) {
            sWrappedConnections.clear();
        }
        sLocalProtectedProhibit.clear();
        sLocalUnprohibited.clear();
        sUserUnprohibitedAtMs.clear();
    }

    private static boolean isMainThread() {
        try {
            Looper main = Looper.getMainLooper();
            return main != null && Looper.myLooper() == main;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Set<String> getEffectiveProtectedPackages() {
        Set<String> persisted = getProtectedBatteryProhibitPackages();
        if (persisted.isEmpty() && sLocalProtectedProhibit.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new HashSet<>(persisted);
        result.removeAll(sLocalUnprohibited);
        result.addAll(sLocalProtectedProhibit);
        if (!sUserUnprohibitedAtMs.isEmpty()) {
            long now = SystemClock.uptimeMillis();
            for (String pkg : new ArrayList<>(result)) {
                Long ts = sUserUnprohibitedAtMs.get(pkg);
                if (ts != null) {
                    if (now - ts < USER_UNPROHIBIT_WINDOW_MS) {
                        result.remove(pkg);
                    } else {
                        sUserUnprohibitedAtMs.remove(pkg, ts);
                    }
                }
            }
        }
        return result;
    }

    private static boolean isProtectedProhibitPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        Long unprohibitedAt = sUserUnprohibitedAtMs.get(pkg);
        if (unprohibitedAt != null) {
            if (SystemClock.uptimeMillis() - unprohibitedAt < USER_UNPROHIBIT_WINDOW_MS) {
                return false;
            }
            sUserUnprohibitedAtMs.remove(pkg, unprohibitedAt);
        }
        if (sLocalUnprohibited.contains(pkg)) return false;
        if (sLocalProtectedProhibit.contains(pkg)) return true;
        return getProtectedBatteryProhibitPackages().contains(pkg);
    }

    private static boolean isPackageInstalled(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return false;
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pm == null) return true;
            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
            return info != null;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void recordProhibitChoiceAsync(final Context ctx, final String pkg, final boolean prohibit) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        attachAppContextAndRefresh(appCtx);
        new Thread(() -> {
            try {
                Uri uri = Uri.parse("content://" + SETTINGS_AUTHORITY);
                Bundle extras = new Bundle();
                extras.putBoolean(SettingsProvider.EXTRA_PROHIBIT, prohibit);
                appCtx.getContentResolver().call(
                        uri, SettingsProvider.METHOD_RECORD_BATTERY_PROHIBIT, pkg, extras);
            } catch (Throwable t) {
                log("BatteryBlacklistHooks recordProhibitChoice failed for " + pkg + ": " + t);
            }
        }, "ColorOSMod-ProhibitRecord").start();
    }

    private static void hookOplusSettingsReadConfig(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.oplus.settings.OplusSettings", cl);
            if (cls == null) return;
            XposedHelpers.findAndHookMethod(
                    cls,
                    "readConfig",
                    Context.class,
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Context ctx = param.args[0] instanceof Context ? (Context) param.args[0] : null;
                            if (ctx != null) attachAppContextAndRefresh(ctx);
                            if (!isEnabled() || param.hasThrowable()) return;
                            String path = (String) param.args[1];
                            if (path == null) return;
                            if (path.endsWith(HIDE_PROHIBIT_XML)) {
                                InputStream original = (InputStream) param.getResult();
                                if (original == null) return;
                                String version = extractVersionAndClose(original);
                                String emptyXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                                        + "<filter-conf>\n"
                                        + "    <version>" + version + "</version>\n"
                                        + "</filter-conf>\n";
                                param.setResult(new ByteArrayInputStream(
                                        emptyXml.getBytes(StandardCharsets.UTF_8)));
                            } else if (path.contains(POWER_CONTROL_WL)) {
                                InputStream original = (InputStream) param.getResult();
                                closeQuietly(original);
                                String emptyXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                                        + "<gs><filter-name>power_control_white_list</filter-name></gs>\n";
                                param.setResult(new ByteArrayInputStream(
                                        emptyXml.getBytes(StandardCharsets.UTF_8)));
                            } else if (path.endsWith(ALLOW_PROHIBIT_XML)) {
                                handleAllowProhibitRead(param, ctx);
                            }
                        }
                    });
            log("HOOK OK OplusSettings#readConfig (battery blacklist)");
        } catch (Throwable t) {
            log("HOOK WARN OplusSettings#readConfig failed: " + t);
        }
    }

    private static void handleAllowProhibitRead(XC_MethodHook.MethodHookParam param, Context ctx) {
        if (Boolean.TRUE.equals(sInSelfHealWrite.get())) return;
        Set<String> protectedPkgs = getEffectiveProtectedPackages();
        if (protectedPkgs.isEmpty()) return;
        InputStream original = (InputStream) param.getResult();
        if (original == null) return;
        byte[] raw = readBytesAndClose(original);
        if (raw == null) return;
        try {
            List<String> allow = new ArrayList<>();
            List<String> prohibit = new ArrayList<>();
            List<String> intelligent = new ArrayList<>();
            parseAllowProhibitXml(new String(raw, StandardCharsets.UTF_8), allow, prohibit, intelligent);

            List<String> healedPkgs = new ArrayList<>();
            for (String pkg : protectedPkgs) {
                if (!isPackageInstalled(ctx, pkg)) continue;
                boolean removedAllow = allow.remove(pkg);
                boolean removedIntelligent = intelligent.remove(pkg);
                boolean addedProhibit = false;
                if (!prohibit.contains(pkg)) {
                    prohibit.add(pkg);
                    addedProhibit = true;
                }
                if (removedAllow || removedIntelligent || addedProhibit) {
                    healedPkgs.add(pkg);
                }
            }
            if (healedPkgs.isEmpty()) {
                param.setResult(new ByteArrayInputStream(raw));
                return;
            }
            byte[] patched = serializeAllowProhibitXml(allow, prohibit, intelligent);
            param.setResult(new ByteArrayInputStream(patched));
            scheduleSelfHealProhibit(ctx, allow, prohibit, healedPkgs);
        } catch (Throwable t) {
            param.setResult(new ByteArrayInputStream(raw));
        }
    }

    private static void scheduleSelfHealProhibit(
            final Context ctx,
            final List<String> allow,
            final List<String> prohibit,
            final List<String> healedPkgs) {
        if (ctx == null || healedPkgs.isEmpty()) return;
        if (!sSelfHealInFlight.compareAndSet(false, true)) return;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final List<String> allowCopy = new ArrayList<>(allow);
        final List<String> prohibitCopy = new ArrayList<>(prohibit);
        final List<String> pkgsCopy = new ArrayList<>(healedPkgs);
        new Thread(() -> {
            try {
                Method writer = sWriteAllowProhibitMethod;
                if (writer != null) {
                    sInSelfHealWrite.set(Boolean.TRUE);
                    try {
                        writer.invoke(null, allowCopy, prohibitCopy, appCtx, Boolean.TRUE);
                    } finally {
                        sInSelfHealWrite.remove();
                    }
                }
                applyProhibitAppOps(appCtx, pkgsCopy);
                notifyRemoteGuardElfProhibit(pkgsCopy);
                log("BatteryBlacklistHooks self-healed prohibit state for " + pkgsCopy);
            } catch (Throwable t) {
                log("BatteryBlacklistHooks self-heal failed: " + t);
            } finally {
                sSelfHealInFlight.set(false);
            }
        }, "ColorOSMod-ProhibitHeal").start();
    }

    private static void applyProhibitAppOps(Context ctx, List<String> pkgs) {
        try {
            AppOpsManager aom = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            PackageManager pm = ctx.getPackageManager();
            if (aom == null || pm == null) return;
            Method setMode = XposedHelpers.findMethodExactIfExists(
                    AppOpsManager.class, "setMode", int.class, int.class, String.class, int.class);
            if (setMode == null) return;
            for (String pkg : pkgs) {
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    if (ai == null) continue;
                    setMode.invoke(aom, OP_RUN_IN_BACKGROUND, ai.uid, pkg, APPOPS_MODE_IGNORED);
                    setMode.invoke(aom, OP_RUN_ANY_IN_BACKGROUND, ai.uid, pkg, APPOPS_MODE_IGNORED);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void notifyRemoteGuardElfProhibit(List<String> pkgs) {
        IBinder binder = sRemoteGuardElfBinder;
        if (binder == null || !binder.isBinderAlive()) return;
        for (String pkg : pkgs) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(GUARD_ELF_DESCRIPTOR);
                data.writeString(pkg);
                data.writeInt(GUARD_ELF_POLICY_PROHIBIT);
                binder.transact(sGuardElfPolicyChangeCode, data, reply, 0);
                reply.readException();
            } catch (Throwable ignored) {
            } finally {
                reply.recycle();
                data.recycle();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void hookAllowProhibitWriter(ClassLoader cl) {
        try {
            Class<?> utilsCls = XposedHelpers.findClassIfExists("com.oplus.common.util.Utils", cl);
            if (utilsCls == null) return;
            Method matched = null;
            int matchCount = 0;
            for (Method m : utilsCls.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                if (m.getReturnType() != void.class) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 4
                        && p[0] == List.class
                        && p[1] == List.class
                        && p[2] == Context.class
                        && p[3] == boolean.class) {
                    matched = m;
                    matchCount++;
                }
            }
            if (matchCount != 1 || matched == null) {
                log("HOOK WARN Utils allow_prohibit writer unique match failed: count=" + matchCount);
                return;
            }
            matched.setAccessible(true);
            sWriteAllowProhibitMethod = matched;
            XposedBridge.hookMethod(matched, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(sInSelfHealWrite.get())) return;
                    Context ctx = param.args[2] instanceof Context ? (Context) param.args[2] : null;
                    if (ctx != null) attachAppContextAndRefresh(ctx);
                    if (!isEnabled()) return;
                    Set<String> protectedPkgs = getEffectiveProtectedPackages();
                    if (protectedPkgs.isEmpty()) return;
                    List<String> allow = param.args[0] instanceof List ? (List<String>) param.args[0] : null;
                    List<String> prohibit = param.args[1] instanceof List ? (List<String>) param.args[1] : null;
                    if (prohibit == null) return;
                    for (String pkg : protectedPkgs) {
                        if (!isPackageInstalled(ctx, pkg)) continue;
                        if (allow != null) allow.remove(pkg);
                        if (!prohibit.contains(pkg)) {
                            prohibit.add(pkg);
                        }
                    }
                }
            });
            log("HOOK OK Utils#" + matched.getName() + " allow_prohibit writer guard (battery blacklist)");
        } catch (Throwable t) {
            log("HOOK WARN Utils allow_prohibit writer guard failed: " + t);
        }
    }

    private static void hookAppOpsResetGuard(ClassLoader cl) {
        try {
            Method setMode = XposedHelpers.findMethodExactIfExists(
                    AppOpsManager.class, "setMode", int.class, int.class, String.class, int.class);
            if (setMode == null) return;
            XposedBridge.hookMethod(setMode, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled()) return;
                    int op = (Integer) param.args[0];
                    int mode = (Integer) param.args[3];
                    if ((op == OP_RUN_IN_BACKGROUND || op == OP_RUN_ANY_IN_BACKGROUND)
                            && mode == APPOPS_MODE_ALLOWED) {
                        String pkg = param.args[2] instanceof String ? (String) param.args[2] : null;
                        if (isProtectedProhibitPackage(pkg)) {
                            param.setResult(null);
                        }
                    }
                }
            });
            log("HOOK OK AppOpsManager#setMode reset guard (battery blacklist)");
        } catch (Throwable t) {
            log("HOOK WARN AppOpsManager#setMode guard failed: " + t);
        }
    }

    private static void hookRemoteGuardElfBind(ClassLoader cl) {
        XC_MethodHook bindHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Intent intent = param.args[0] instanceof Intent ? (Intent) param.args[0] : null;
                ServiceConnection conn = param.args[1] instanceof ServiceConnection
                        ? (ServiceConnection) param.args[1]
                        : null;
                if (intent == null || conn == null) return;
                if (!ACTION_REMOTE_GUARD_ELF.equals(intent.getAction())) return;
                if (conn instanceof GuardElfServiceConnectionProxy) return;
                param.args[1] = wrapServiceConnection(conn);
            }
        };
        XC_MethodHook unbindHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                ServiceConnection conn = param.args[0] instanceof ServiceConnection
                        ? (ServiceConnection) param.args[0]
                        : null;
                if (conn == null) return;
                ServiceConnection wrapped;
                synchronized (CONN_LOCK) {
                    wrapped = sWrappedConnections.remove(conn);
                }
                if (wrapped != null) {
                    param.args[0] = wrapped;
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(
                    ContextWrapper.class, "bindService",
                    Intent.class, ServiceConnection.class, int.class, bindHook);
            XposedHelpers.findAndHookMethod(
                    ContextWrapper.class, "unbindService",
                    ServiceConnection.class, unbindHook);
            Class<?> contextImpl = XposedHelpers.findClassIfExists("android.app.ContextImpl", cl);
            if (contextImpl != null) {
                XposedHelpers.findAndHookMethod(
                        contextImpl, "bindService",
                        Intent.class, ServiceConnection.class, int.class, bindHook);
                XposedHelpers.findAndHookMethod(
                        contextImpl, "unbindService",
                        ServiceConnection.class, unbindHook);
            }
            log("HOOK OK RemoteGuardElfService binder guard (battery blacklist)");
        } catch (Throwable t) {
            log("HOOK WARN RemoteGuardElfService binder guard failed: " + t);
        }
    }

    private static ServiceConnection wrapServiceConnection(ServiceConnection orig) {
        synchronized (CONN_LOCK) {
            ServiceConnection existing = sWrappedConnections.get(orig);
            if (existing != null) return existing;
            ServiceConnection wrapped = new GuardElfServiceConnectionProxy(orig);
            sWrappedConnections.put(orig, wrapped);
            return wrapped;
        }
    }

    private static final class GuardElfServiceConnectionProxy implements ServiceConnection {
        private final ServiceConnection mDelegate;

        GuardElfServiceConnectionProxy(ServiceConnection delegate) {
            mDelegate = delegate;
        }

        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            sRemoteGuardElfBinder = service;
            IBinder guarded = service != null ? new GuardElfBinderProxy(service) : null;
            mDelegate.onServiceConnected(name, guarded);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            sRemoteGuardElfBinder = null;
            mDelegate.onServiceDisconnected(name);
        }

        @Override
        public void onBindingDied(ComponentName name) {
            sRemoteGuardElfBinder = null;
            mDelegate.onBindingDied(name);
        }

        @Override
        public void onNullBinding(ComponentName name) {
            mDelegate.onNullBinding(name);
        }
    }

    private static final class GuardElfBinderProxy implements IBinder {
        private final IBinder mTarget;

        GuardElfBinderProxy(IBinder target) {
            mTarget = target;
        }

        @Override
        public boolean transact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (isEnabled() && data != null) {
                boolean shouldBlock = false;
                int savedPos = data.dataPosition();
                try {
                    data.setDataPosition(0);
                    data.enforceInterface(GUARD_ELF_DESCRIPTOR);
                    String pkg = data.readString();
                    if (pkg != null && !pkg.isEmpty() && data.dataAvail() == 4) {
                        int policy = data.readInt();
                        if (policy >= 1 && policy <= 3) {
                            sGuardElfPolicyChangeCode = code;
                            if (policy != GUARD_ELF_POLICY_PROHIBIT && isProtectedProhibitPackage(pkg)) {
                                shouldBlock = true;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    data.setDataPosition(savedPos);
                }
                if (shouldBlock) {
                    if (reply != null) {
                        reply.writeNoException();
                    }
                    return true;
                }
            }
            return mTarget.transact(code, data, reply, flags);
        }

        @Override
        public String getInterfaceDescriptor() throws RemoteException {
            return mTarget.getInterfaceDescriptor();
        }

        @Override
        public boolean pingBinder() {
            return mTarget.pingBinder();
        }

        @Override
        public boolean isBinderAlive() {
            return mTarget.isBinderAlive();
        }

        @Override
        public IInterface queryLocalInterface(String descriptor) {
            return mTarget.queryLocalInterface(descriptor);
        }

        @Override
        public void dump(FileDescriptor fd, String[] args) throws RemoteException {
            mTarget.dump(fd, args);
        }

        @Override
        public void dumpAsync(FileDescriptor fd, String[] args) throws RemoteException {
            mTarget.dumpAsync(fd, args);
        }

        @Override
        public void linkToDeath(DeathRecipient recipient, int flags) throws RemoteException {
            mTarget.linkToDeath(recipient, flags);
        }

        @Override
        public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
            return mTarget.unlinkToDeath(recipient, flags);
        }
    }

    private static void hookEnhancedConfirmation(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "android.app.ecm.EnhancedConfirmationManager", cl);
            if (cls == null) return;
            XposedHelpers.findAndHookMethod(
                    cls,
                    "isRestricted",
                    String.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isEnabled()) return;
                            if (ECM_RUN_IN_BACKGROUND.equals(param.args[1])) {
                                param.setResult(Boolean.FALSE);
                            }
                        }
                    });
            log("HOOK OK EnhancedConfirmationManager#isRestricted (battery blacklist)");
        } catch (Throwable t) {
            log("HOOK WARN EnhancedConfirmationManager#isRestricted failed: " + t);
        }
    }

    private static void hookOplusWhiteList(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "android.app.OplusWhiteListManager", cl);
            if (cls == null) return;
            XposedHelpers.findAndHookMethod(
                    cls,
                    "getGlobalWhiteList",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isEnabled()) return;
                            param.setResult(new ArrayList<String>());
                        }
                    });
            log("HOOK OK OplusWhiteListManager#getGlobalWhiteList() (battery blacklist)");
        } catch (Throwable t) {
            log("HOOK WARN OplusWhiteListManager#getGlobalWhiteList() failed: " + t);
        }
    }

    private static void hookDevicePolicyHiddenList(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "android.os.oplusdevicepolicy.OplusDevicepolicyManager", cl);
            if (cls == null) return;
            XposedHelpers.findAndHookMethod(
                    cls,
                    "getList",
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isEnabled()) return;
                            if (POLICY_HIDDEN_POWER_SAVING.equals(param.args[0])) {
                                param.setResult(Collections.emptyList());
                            }
                        }
                    });
            log("HOOK OK OplusDevicepolicyManager#getList (battery blacklist)");
        } catch (Throwable t) {
            log("HOOK WARN OplusDevicepolicyManager#getList failed: " + t);
        }
    }

    private static void hookPowerControlUi(ClassLoader cl) {
        try {
            Class<?> activityCls = XposedHelpers.findClassIfExists(
                    "com.oplus.powermanager.fuelgaue.PowerControlActivity", cl);
            if (activityCls != null) {
                XposedHelpers.findAndHookMethod(
                        activityCls,
                        "onCreate",
                        Bundle.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Activity act = (Activity) param.thisObject;
                                Intent intent = act.getIntent();
                                String pkg = intent != null ? intent.getStringExtra("pkgName") : null;
                                String drainType = intent != null ? intent.getStringExtra("drainType") : null;
                                boolean isAppTarget = pkg != null && !pkg.isEmpty()
                                        && !"SCREEN".equals(drainType)
                                        && !"FEATURE".equals(drainType);
                                synchronized (ACTIVITY_LOCK) {
                                    sPowerControlActivityPkgs.put(act, isAppTarget ? pkg : "");
                                }
                            }
                        });
                log("HOOK OK PowerControlActivity#onCreate (battery blacklist)");
            }
        } catch (Throwable t) {
            log("HOOK WARN PowerControlActivity#onCreate failed: " + t);
        }

        try {
            Class<?> prefCls = XposedHelpers.findClassIfExists(
                    "androidx.preference.Preference", cl);
            if (prefCls == null) return;
            XC_MethodHook forceTrueHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled()) return;
                    if (!Boolean.FALSE.equals(param.args[0])) return;
                    String key = readPreferenceKey(param.thisObject);
                    if (key == null) return;
                    if (KEY_PROHIBIT_SWITCH.equals(key)
                            || KEY_BACKGROUND_SWITCH.equals(key)
                            || KEY_INTELLIGENT_SWITCH.equals(key)) {
                        param.args[0] = Boolean.TRUE;
                    } else if (KEY_POWER_LIMIT_CATEGORY.equals(key)
                            && getPowerControlTargetPkg(param.thisObject) != null) {
                        param.args[0] = Boolean.TRUE;
                    }
                }
            };
            XposedBridge.hookAllMethods(prefCls, "setVisible", forceTrueHook);
            XposedBridge.hookAllMethods(prefCls, "setEnabled", forceTrueHook);
            XposedBridge.hookAllMethods(prefCls, "setSelectable", forceTrueHook);

            XposedHelpers.findAndHookMethod(
                    prefCls,
                    "callChangeListener",
                    Object.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isEnabled()) return;
                            if (!Boolean.TRUE.equals(param.args[0])) return;
                            String key = readPreferenceKey(param.thisObject);
                            if (key == null) return;
                            String pkg = getPowerControlTargetPkg(param.thisObject);
                            if (pkg == null) return;
                            Context ctx = readPreferenceContext(param.thisObject);
                            if (KEY_PROHIBIT_SWITCH.equals(key)) {
                                sUserUnprohibitedAtMs.remove(pkg);
                                sLocalUnprohibited.remove(pkg);
                                sLocalProtectedProhibit.add(pkg);
                                recordProhibitChoiceAsync(ctx, pkg, true);
                            } else if (KEY_BACKGROUND_SWITCH.equals(key)
                                    || KEY_INTELLIGENT_SWITCH.equals(key)) {
                                sUserUnprohibitedAtMs.put(pkg, SystemClock.uptimeMillis());
                                sLocalProtectedProhibit.remove(pkg);
                                sLocalUnprohibited.add(pkg);
                                recordProhibitChoiceAsync(ctx, pkg, false);
                            }
                        }
                    });
            log("HOOK OK Preference visibility/change tracking (battery blacklist)");
        } catch (Throwable t) {
            log("HOOK WARN Preference hooks failed: " + t);
        }
    }

    private static String readPreferenceKey(Object pref) {
        try {
            Object k = XposedHelpers.callMethod(pref, "getKey");
            return k instanceof String ? (String) k : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Context readPreferenceContext(Object pref) {
        try {
            Object ctxObj = XposedHelpers.callMethod(pref, "getContext");
            return ctxObj instanceof Context ? (Context) ctxObj : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String getPowerControlTargetPkg(Object pref) {
        try {
            Context ctx = readPreferenceContext(pref);
            Activity act = unwrapActivity(ctx);
            if (act == null) return null;
            synchronized (ACTIVITY_LOCK) {
                String pkg = sPowerControlActivityPkgs.get(act);
                return pkg != null && !pkg.isEmpty() ? pkg : null;
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Activity unwrapActivity(Context ctx) {
        Context cur = ctx;
        int depth = 0;
        while (cur instanceof ContextWrapper && !(cur instanceof Activity) && depth++ < 8) {
            cur = ((ContextWrapper) cur).getBaseContext();
        }
        return cur instanceof Activity ? (Activity) cur : null;
    }

    private static void parseAllowProhibitXml(
            String xml, List<String> allow, List<String> prohibit, List<String> intelligent)
            throws Exception {
        XmlPullParser parser = Xml.newPullParser();
        parser.setInput(new StringReader(xml));
        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String tag = parser.getName();
                if ("allow".equals(tag) || "prohibit".equals(tag) || "intelligent".equals(tag)) {
                    int next = parser.next();
                    if (next == XmlPullParser.TEXT) {
                        String text = parser.getText();
                        if (text != null && !text.isEmpty()) {
                            if ("allow".equals(tag) && !allow.contains(text)) {
                                allow.add(text);
                            } else if ("prohibit".equals(tag) && !prohibit.contains(text)) {
                                prohibit.add(text);
                            } else if ("intelligent".equals(tag) && !intelligent.contains(text)) {
                                intelligent.add(text);
                            }
                        }
                    }
                }
            }
            event = parser.next();
        }
    }

    private static byte[] serializeAllowProhibitXml(
            List<String> allow, List<String> prohibit, List<String> intelligent) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        XmlSerializer ser = Xml.newSerializer();
        ser.setOutput(baos, "UTF-8");
        ser.startDocument(null, Boolean.TRUE);
        ser.startTag(null, "gs");
        ser.startTag(null, "filter-name");
        ser.text("allow_prohibit");
        ser.endTag(null, "filter-name");
        for (String pkg : allow) {
            if (pkg != null && !pkg.isEmpty()) {
                ser.startTag(null, "allow");
                ser.text(pkg);
                ser.endTag(null, "allow");
            }
        }
        for (String pkg : prohibit) {
            if (pkg != null && !pkg.isEmpty()) {
                ser.startTag(null, "prohibit");
                ser.text(pkg);
                ser.endTag(null, "prohibit");
            }
        }
        for (String pkg : intelligent) {
            if (pkg != null && !pkg.isEmpty()) {
                ser.startTag(null, "intelligent");
                ser.text(pkg);
                ser.endTag(null, "intelligent");
            }
        }
        ser.endTag(null, "gs");
        ser.endDocument();
        ser.flush();
        return baos.toByteArray();
    }

    private static byte[] readBytesAndClose(InputStream in) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) >= 0) {
                baos.write(buf, 0, n);
                if (baos.size() > 512 * 1024) break;
            }
            return baos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    private static String extractVersionAndClose(InputStream in) {
        byte[] raw = readBytesAndClose(in);
        if (raw != null) {
            String text = new String(raw, StandardCharsets.UTF_8);
            Matcher m = VERSION_PATTERN.matcher(text);
            if (m.find()) {
                return m.group(1);
            }
        }
        return "20250903";
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
