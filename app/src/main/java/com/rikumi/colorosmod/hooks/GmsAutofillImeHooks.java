package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBoolCached;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;

import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Prevents Google Play Services' auxiliary Autofill IME proxy
 * ({@code com.google.android.gms/.autofill.service.AutofillInputMethodServiceProxy})
 * from being auto-enabled or exposed as an input method, without affecting
 * {@code com.google.android.gms/.autofill.service.AutofillService} or inline autofill
 * used by other IMEs such as Gboard.
 */
public final class GmsAutofillImeHooks {
    public static final String KEY = "block_gms_autofill_ime_enabled";

    static final String GMS_PACKAGE = "com.google.android.gms";
    static final String AUTOFILL_IME_CLASS =
            "com.google.android.gms.autofill.service.AutofillInputMethodServiceProxy";
    static final String AUTOFILL_IME_SHORT_CLASS =
            ".autofill.service.AutofillInputMethodServiceProxy";
    static final String AUTOFILL_IME_ID = GMS_PACKAGE + "/" + AUTOFILL_IME_SHORT_CLASS;
    static final String AUTOFILL_IME_ID_FULL = GMS_PACKAGE + "/" + AUTOFILL_IME_CLASS;

    private static final String PMS_CLASS = "com.android.server.pm.PackageManagerService";
    private static final String IMMS_CLASS = "com.android.server.inputmethod.InputMethodManagerService";
    private static final String IMMS_EXT_CLASS = "com.android.server.inputmethod.InputMethodManagerServiceExtImpl";

    private static volatile boolean hooksInstalled;
    private static volatile ClassLoader systemClassLoader;
    private static volatile Boolean lastEnabled;

    private GmsAutofillImeHooks() {}

    static boolean isTargetComponent(String packageName, String className) {
        if (!GMS_PACKAGE.equals(packageName) || className == null) return false;
        return AUTOFILL_IME_CLASS.equals(className) || AUTOFILL_IME_SHORT_CLASS.equals(className);
    }

    static boolean isTargetImeId(String packageName, String imeId) {
        if (imeId != null && (AUTOFILL_IME_ID.equals(imeId) || AUTOFILL_IME_ID_FULL.equals(imeId))) {
            return true;
        }
        if (!GMS_PACKAGE.equals(packageName) || imeId == null) return false;
        int slash = imeId.indexOf('/');
        if (slash < 0 || slash + 1 >= imeId.length()) return false;
        return isTargetComponent(packageName, imeId.substring(slash + 1));
    }

    static boolean shouldBlockEnable(
            boolean featureEnabled,
            boolean isComponent,
            String packageName,
            String className,
            int newState) {
        return featureEnabled
                && isComponent
                && newState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                && isTargetComponent(packageName, className);
    }

    public static synchronized void hook(ClassLoader loader) {
        if (loader == null) return;
        systemClassLoader = loader;
        if (hooksInstalled) return;

        boolean pmsOk = false;
        boolean immsOk = false;

        try {
            Class<?> pmsClass = XposedHelpers.findClass(PMS_CLASS, loader);
            XposedBridge.hookAllMethods(pmsClass, "setEnabledSettingInternalLocked", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled()) return;
                    Object setting = findComponentEnabledSetting(param.args);
                    if (setting == null) return;
                    try {
                        boolean isComponent = Boolean.TRUE.equals(
                                XposedHelpers.callMethod(setting, "isComponent"));
                        if (!isComponent) return;
                        String pkg = (String) XposedHelpers.callMethod(setting, "getPackageName");
                        String cls = (String) XposedHelpers.callMethod(setting, "getClassName");
                        int state = ((Number) XposedHelpers.callMethod(setting, "getEnabledState")).intValue();
                        if (shouldBlockEnable(true, true, pkg, cls, state)) {
                            param.setResult(false);
                        }
                    } catch (Throwable error) {
                        log("GmsAutofillImeHooks PMS filter error: " + error);
                    }
                }
            });
            pmsOk = true;
        } catch (Throwable error) {
            log("HOOK FAIL GmsAutofillImeHooks PMS: " + error);
        }

        try {
            Class<?> immsExtClass = XposedHelpers.findClassIfExists(IMMS_EXT_CLASS, loader);
            if (immsExtClass != null) {
                XposedHelpers.findAndHookDeclaredMethod(immsExtClass,
                        "shouldHideInputMethodService", String.class, String.class, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (Boolean.TRUE.equals(param.getResult())) return;
                                if (!isEnabled()) return;
                                String pkg = (String) param.args[0];
                                String methodId = (String) param.args[1];
                                if (isTargetImeId(pkg, methodId)) {
                                    param.setResult(true);
                                }
                            }
                        });
                immsOk = true;
            }
        } catch (Throwable error) {
            log("HOOK FAIL GmsAutofillImeHooks IMMS ext: " + error);
        }

        try {
            Class<?> immsClass = XposedHelpers.findClass(IMMS_CLASS, loader);
            XposedBridge.hookAllMethods(immsClass, "filterInputMethodServices", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args.length < 3 || !(param.args[2] instanceof List<?> raw)) {
                        return;
                    }
                    ArrayList<Object> filtered = null;
                    for (int i = 0; i < raw.size(); i++) {
                        Object item = raw.get(i);
                        if (item instanceof ResolveInfo ri && ri.serviceInfo != null
                                && isTargetComponent(ri.serviceInfo.packageName, ri.serviceInfo.name)) {
                            if (filtered == null) {
                                filtered = new ArrayList<>(raw.size() - 1);
                                for (int j = 0; j < i; j++) filtered.add(raw.get(j));
                            }
                        } else if (filtered != null) {
                            filtered.add(item);
                        }
                    }
                    if (filtered != null) {
                        param.args[2] = filtered;
                    }
                }
            });
            immsOk = true;
        } catch (Throwable error) {
            log("HOOK FAIL GmsAutofillImeHooks IMMS filter: " + error);
        }

        hooksInstalled = pmsOk || immsOk;
        if (hooksInstalled) {
            log("HOOK OK GmsAutofillImeHooks (pms=" + pmsOk + ", imms=" + immsOk + ")");
        }
    }

    public static void onSettingsChanged() {
        boolean enabled = isEnabled();
        Boolean previous = lastEnabled;
        if (previous != null && previous == enabled) return;
        lastEnabled = enabled;
        // On first snapshot load, only apply actively if enabled; on user toggle off, restore default.
        if (previous == null && !enabled) return;
        scheduleApplyState(enabled, previous != null && previous && !enabled);
    }

    private static boolean isEnabled() {
        return readBoolCached(KEY, false);
    }

    private static Object findComponentEnabledSetting(Object[] args) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg != null && "android.content.pm.PackageManager$ComponentEnabledSetting"
                    .equals(arg.getClass().getName())) {
                return arg;
            }
        }
        return null;
    }

    private static void scheduleApplyState(boolean blockEnabled, boolean restoreDefault) {
        ClassLoader loader = systemClassLoader;
        if (loader == null) return;
        try {
            Object imms = resolveImms(loader);
            if (imms == null) return;
            Object ioHandlerObj = XposedHelpers.getObjectField(imms, "mIoHandler");
            Runnable task = () -> applyStateOnIoThread(loader, imms, blockEnabled, restoreDefault);
            if (ioHandlerObj instanceof Handler handler) {
                handler.post(task);
            } else {
                new Thread(task, "ColorOSMod-GmsImeRefresh").start();
            }
        } catch (Throwable error) {
            log("GmsAutofillImeHooks scheduleApplyState failed: " + error);
        }
    }

    private static Object resolveImms(ClassLoader loader) {
        try {
            Class<?> immsClass = XposedHelpers.findClass(IMMS_CLASS, loader);
            Object staticExt = XposedHelpers.getStaticObjectField(immsClass, "sImmsStaticExt");
            if (staticExt != null) {
                Object service = XposedHelpers.callMethod(staticExt, "getService");
                if (service != null) return service;
            }
        } catch (Throwable ignored) {}
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object binder = XposedHelpers.callStaticMethod(sm, "getService", "input_method");
            if (binder != null) {
                Object cb = XposedHelpers.getObjectField(binder, "mCallback");
                if (cb != null) return cb;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void applyStateOnIoThread(
            ClassLoader loader, Object imms, boolean blockEnabled, boolean restoreDefault) {
        long ident = Binder.clearCallingIdentity();
        try {
            if (!XposedHelpers.getBooleanField(imms, "mSystemReady")) {
                return;
            }
            Object userManagerInternal = XposedHelpers.getObjectField(imms, "mUserManagerInternal");
            int[] userIds = (int[]) XposedHelpers.callMethod(userManagerInternal, "getUserIds");
            if (userIds == null || userIds.length == 0) return;

            if (blockEnabled) {
                updateComponentStateForUsers(userIds, PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
            } else if (restoreDefault) {
                updateComponentStateForUsers(userIds, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT);
            }

            refreshImmsForUsers(loader, imms, userIds);
        } catch (Throwable error) {
            log("GmsAutofillImeHooks applyState failed: " + error);
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private static void updateComponentStateForUsers(int[] userIds, int targetState) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) XposedHelpers.callStaticMethod(sm, "getService", "package");
            if (binder == null) return;
            Class<?> stub = Class.forName("android.content.pm.IPackageManager$Stub");
            Object ipm = XposedHelpers.callStaticMethod(stub, "asInterface", binder);
            if (ipm == null) return;
            ComponentName component = new ComponentName(GMS_PACKAGE, AUTOFILL_IME_CLASS);
            for (int userId : userIds) {
                try {
                    int current = ((Number) XposedHelpers.callMethod(
                            ipm, "getComponentEnabledSetting", component, userId)).intValue();
                    if (current == targetState) continue;
                    try {
                        XposedHelpers.callMethod(ipm, "setComponentEnabledSetting",
                                component, targetState, PackageManager.DONT_KILL_APP, userId, "android");
                    } catch (NoSuchMethodError e) {
                        XposedHelpers.callMethod(ipm, "setComponentEnabledSetting",
                                component, targetState, PackageManager.DONT_KILL_APP, userId);
                    }
                } catch (Throwable ignored) {
                    // GMS may not be installed for this user.
                }
            }
        } catch (Throwable error) {
            log("GmsAutofillImeHooks updateComponentStateForUsers failed: " + error);
        }
    }

    @SuppressWarnings("unchecked")
    private static void refreshImmsForUsers(ClassLoader loader, Object imms, int[] userIds)
            throws ReflectiveOperationException {
        Class<?> immsClass = XposedHelpers.findClass(IMMS_CLASS, loader);
        Class<?> imfLockClass = XposedHelpers.findClass("com.android.server.inputmethod.ImfLock", loader);
        Class<?> subtypeRepoClass = XposedHelpers.findClass(
                "com.android.server.inputmethod.AdditionalSubtypeMapRepository", loader);
        Class<?> settingsClass = XposedHelpers.findClass(
                "com.android.server.inputmethod.InputMethodSettings", loader);
        Class<?> settingsRepoClass = XposedHelpers.findClass(
                "com.android.server.inputmethod.InputMethodSettingsRepository", loader);
        Context context = (Context) XposedHelpers.getObjectField(imms, "mContext");

        synchronized (imfLockClass) {
            if (!XposedHelpers.getBooleanField(imms, "mSystemReady")) return;
            for (int userId : userIds) {
                try {
                    Object userData = XposedHelpers.callMethod(imms, "getUserData", userId);
                    if (userData == null) continue;
                    Object additionalSubtypeMap = XposedHelpers.callStaticMethod(
                            subtypeRepoClass, "get", userId);
                    Object rawMethodMap = XposedHelpers.callStaticMethod(
                            immsClass, "queryRawInputMethodServiceMap", context, userId);
                    Object rawRef = XposedHelpers.getObjectField(userData, "mRawInputMethodMap");
                    if (rawRef instanceof AtomicReference<?> ref) {
                        ((AtomicReference<Object>) ref).set(rawMethodMap);
                    }
                    Object unlockedObj = XposedHelpers.getObjectField(userData, "mIsUnlockingOrUnlocked");
                    boolean unlocked = Boolean.TRUE.equals(XposedHelpers.callMethod(unlockedObj, "get"));
                    Object methodMap = XposedHelpers.callMethod(
                            rawMethodMap, "toInputMethodMap", additionalSubtypeMap, 0, unlocked);
                    Object newSettings = XposedHelpers.callStaticMethod(
                            settingsClass, "create", methodMap, userId);
                    XposedHelpers.callStaticMethod(settingsRepoClass, "put", userId, newSettings);
                    XposedHelpers.callMethod(imms, "postInputMethodSettingUpdatedLocked", false, userId);
                    XposedHelpers.callMethod(imms, "updateInputMethodsFromSettingsLocked", true, userId);
                } catch (Throwable error) {
                    log("GmsAutofillImeHooks refresh user " + userId + " failed: " + error);
                }
            }
        }
    }
}
