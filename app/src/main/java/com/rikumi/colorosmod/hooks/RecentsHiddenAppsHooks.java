package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class RecentsHiddenAppsHooks {
    private static final String FILTER_TAG = "OplusRecentTasksFilter";
    private static final String FILTER_HIDDEN_PREFIX = "filter(), hidden: ";
    private static final String APP_LOCK_HANDLER_IFACE =
            "com.oplus.quickstep.applock.IAppLockDataHandler";

    private static volatile String sFilterClass;
    private static volatile String sFilterMethod;
    private static volatile boolean sIsLauncher1763;
    private static volatile boolean sDynamicMatched;
    private static final ConcurrentHashMap<String, Integer> sClassRoleCache = new ConcurrentHashMap<>();
    private static final int ROLE_UNKNOWN = 0;
    private static final int ROLE_RECENTS = 1;
    private static final int ROLE_LOCK = 2;

    static void hook(XC_LoadPackage.LoadPackageParam lp) {
        try {
            sFilterClass = null;
            sFilterMethod = null;
            sIsLauncher1763 = false;
            sDynamicMatched = false;
            sClassRoleCache.clear();

            Method hidden = resolveHiddenMethod(lp);
            if (hidden == null || hidden.getReturnType() != boolean.class) {
                throw new NoSuchMethodException("isHiddenPkg");
            }
            final ClassLoader loader = lp.classLoader;
            XposedBridge.hookMethod(hidden, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (readBool(KEY_RECENTS_SHOW_HIDDEN_ENABLED, false)
                            && inRecentsPath(new Throwable().getStackTrace(), loader)) {
                        p.setResult(false);
                    }
                }
            });
            if (sFilterClass != null) {
                RecentsFilterResolver.rememberFilterClass(loader, sFilterClass);
            }
            log("HOOK OK recents hidden apps: " + hidden.getDeclaringClass().getName()
                    + "#" + hidden.getName()
                    + (sFilterClass != null ? " (filter=" + sFilterClass + "#" + sFilterMethod + ")" : ""));
        } catch (Throwable error) { log("recents hidden apps hook unavailable: " + error); }
    }

    private static Method resolveHiddenMethod(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        ClassLoader cl = lp.classLoader;
        Class<?> privacy = XposedHelpers.findClassIfExists(
                "com.oplus.quickstep.privacy.OplusPrivacyManager", cl);
        if (privacy != null) {
            return privacy.getDeclaredMethod("isHiddenPkg", String.class, int.class);
        }

        Class<?> grouped = XposedHelpers.findClassIfExists(
                "com.android.wm.shell.shared.GroupedTaskInfo", cl);
        if (grouped != null) {
            // ColorOS 17 (17.6.3): lo7#b filters recent tasks via un7.a (vn7#e).
            Method m1763 = resolveObfuscatedPair(cl, grouped, "lo7", "b", "un7", "a", "e");
            if (m1763 != null) {
                sFilterClass = "lo7";
                sFilterMethod = "b";
                sIsLauncher1763 = true;
                return m1763;
            }
            // ColorOS 17 (F21): tm7#b filters recent tasks via dm7.a#e.
            Method mF21 = resolveObfuscatedPair(cl, grouped, "tm7", "b", "dm7", "a", "e");
            if (mF21 != null) {
                sFilterClass = "tm7";
                sFilterMethod = "b";
                return mF21;
            }
        }

        // Fallback: dynamically locate OplusRecentTasksFilter and its isHiddenPkg callee in APK DEX.
        String apkPath = lp.appInfo != null ? lp.appInfo.sourceDir : null;
        if (apkPath != null) {
            DexTarget target = findTargetInApk(apkPath);
            if (target != null) {
                Class<?> privacyCls = XposedHelpers.findClassIfExists(target.privacyClass, cl);
                if (privacyCls != null) {
                    Method discovered = privacyCls.getDeclaredMethod(
                            target.privacyMethod, int.class, String.class);
                    if (discovered.getReturnType() == boolean.class) {
                        sFilterClass = target.filterClass;
                        sFilterMethod = target.filterMethod;
                        sDynamicMatched = true;
                        return discovered;
                    }
                }
            }
        }

        Class<?> legacy = XposedHelpers.findClassIfExists("qp.c", cl);
        if (legacy != null) {
            return legacy.getDeclaredMethod("g", int.class, String.class);
        }
        return null;
    }

    private static Method resolveObfuscatedPair(ClassLoader cl, Class<?> grouped,
            String filterClsName, String filterMethodName,
            String holderClsName, String holderFieldName, String hiddenMethodName) {
        try {
            Class<?> filterCls = XposedHelpers.findClassIfExists(filterClsName, cl);
            if (filterCls == null) return null;
            filterCls.getDeclaredMethod(filterMethodName,
                    int.class, int.class, grouped, java.util.ArrayList.class);
            Class<?> holderCls = XposedHelpers.findClassIfExists(holderClsName, cl);
            if (holderCls == null) return null;
            Method m = holderCls.getDeclaredField(holderFieldName).getType()
                    .getDeclaredMethod(hiddenMethodName, int.class, String.class);
            return m.getReturnType() == boolean.class ? m : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean inRecentsPath(StackTraceElement[] stack) {
        return inRecentsPath(stack, null);
    }

    static boolean inRecentsPath(StackTraceElement[] stack, ClassLoader loader) {
        for (StackTraceElement frame : stack) {
            String name = frame.getClassName();
            // Retain app-lock and payment/content-protection decisions.
            if (name.startsWith("com.oplus.quickstep.applock.")
                    || name.startsWith("com.oplus.quickstep.locksetting.")) return false;
            if (sIsLauncher1763 && (name.equals("p10") || name.equals("q46"))) return false;
            if (loader != null && isObfuscatedDefpackage(name) && classifyClass(name, loader) == ROLE_LOCK) {
                return false;
            }
        }
        String filterClass = sFilterClass;
        String filterMethod = sFilterMethod;
        for (StackTraceElement frame : stack) {
            String name = frame.getClassName();
            if ((name.startsWith("com.android.quickstep.")
                    && !name.toLowerCase(java.util.Locale.ROOT).contains("lock"))
                    || name.startsWith("com.oplus.quickstep.gesture.")
                    || name.startsWith("com.oplus.quickstep.rapidreaction.")
                    || name.equals("com.oplus.quickstep.data.OplusRecentTasksFilter")
                    || (filterClass != null && name.equals(filterClass)
                        && (filterMethod == null || filterMethod.equals(frame.getMethodName())))
                    || (name.equals("tm7") && frame.getMethodName().equals("b"))
                    || name.equals("ko.a") // OplusRecentTasksFilter
                    || name.equals("ha.s")) // PanoramaTaskViewInterruptTouchController callback
                return true;
            if (sIsLauncher1763 && (name.equals("xp7") // OplusRecentsView
                    || name.equals("i3") // AbsSwipeUpHandler
                    || name.equals("b50") // AppToOverviewAnimationProvider
                    || name.equals("la8") // PanoramaTaskViewInterruptTouchController callback
                    || name.equals("m87"))) { // recents animation callback
                return true;
            }
            if (sDynamicMatched && loader != null && isObfuscatedDefpackage(name)
                    && classifyClass(name, loader) == ROLE_RECENTS) {
                return true;
            }
        }
        return false;
    }

    private static boolean isObfuscatedDefpackage(String name) {
        return name != null && name.indexOf('.') < 0 && !name.isEmpty();
    }

    private static int classifyClass(String name, ClassLoader loader) {
        Integer cached = sClassRoleCache.get(name);
        if (cached != null) return cached;
        int role = ROLE_UNKNOWN;
        try {
            Class<?> cls = Class.forName(name, false, loader);
            for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                String cn = c.getName();
                if (cn.startsWith("com.oplus.quickstep.applock.")
                        || cn.startsWith("com.oplus.quickstep.locksetting.")) {
                    role = ROLE_LOCK;
                    break;
                }
                for (Class<?> iface : c.getInterfaces()) {
                    if (APP_LOCK_HANDLER_IFACE.equals(iface.getName())
                            || iface.getName().startsWith("com.oplus.quickstep.locksetting.")) {
                        role = ROLE_LOCK;
                        break;
                    }
                }
                if (role == ROLE_LOCK) break;
                if ((cn.startsWith("com.android.quickstep.")
                        && !cn.toLowerCase(java.util.Locale.ROOT).contains("lock"))
                        || cn.startsWith("com.oplus.quickstep.gesture.")
                        || cn.startsWith("com.oplus.quickstep.rapidreaction.")
                        || cn.equals("com.android.launcher3.anim.AnimationSuccessListener")) {
                    role = ROLE_RECENTS;
                }
            }
        } catch (Throwable ignored) {}
        sClassRoleCache.put(name, role);
        return role;
    }

    static final class DexTarget {
        final String filterClass;
        final String filterMethod;
        final String privacyClass;
        final String privacyMethod;

        DexTarget(String filterClass, String filterMethod, String privacyClass, String privacyMethod) {
            this.filterClass = filterClass;
            this.filterMethod = filterMethod;
            this.privacyClass = privacyClass;
            this.privacyMethod = privacyMethod;
        }
    }

    static DexTarget findTargetInApk(String apkPath) {
        try (ZipFile zip = new ZipFile(apkPath)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("classes") || !name.endsWith(".dex")) continue;
                byte[] dex = readEntry(zip, entry);
                DexTarget hit = scanDex(dex);
                if (hit != null) return hit;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static byte[] readEntry(ZipFile zip, ZipEntry entry) throws Exception {
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(4096, entry.getSize()));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static DexTarget scanDex(byte[] data) {
        if (data.length < 112) return null;
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int strSize = buf.getInt(56);
        int strOff = buf.getInt(60);
        int typeOff = buf.getInt(68);
        int protoOff = buf.getInt(76);
        int mthSize = buf.getInt(88);
        int mthOff = buf.getInt(92);
        int clsSize = buf.getInt(96);
        int clsOff = buf.getInt(100);

        int hiddenStrIdx = -1;
        int filterTagIdx = -1;
        for (int i = 0; i < strSize; i++) {
            String s = readDexString(data, buf, strOff, i);
            if (FILTER_HIDDEN_PREFIX.equals(s)) hiddenStrIdx = i;
            else if (FILTER_TAG.equals(s)) filterTagIdx = i;
            if (hiddenStrIdx >= 0 && filterTagIdx >= 0) break;
        }
        if (hiddenStrIdx < 0 || filterTagIdx < 0) return null;

        int[] posRef = new int[1];
        for (int i = 0; i < clsSize; i++) {
            int base = clsOff + i * 32;
            int classIdx = buf.getInt(base);
            int classDataOff = buf.getInt(base + 24);
            if (classDataOff == 0) continue;
            posRef[0] = classDataOff;
            int sf = readUleb(data, posRef);
            int if_ = readUleb(data, posRef);
            int dm = readUleb(data, posRef);
            int vm = readUleb(data, posRef);
            for (int f = 0; f < sf + if_; f++) {
                readUleb(data, posRef);
                readUleb(data, posRef);
            }
            for (int listIdx = 0; listIdx < 2; listIdx++) {
                int count = listIdx == 0 ? dm : vm;
                int mid = 0;
                for (int m = 0; m < count; m++) {
                    mid += readUleb(data, posRef);
                    readUleb(data, posRef);
                    int codeOff = readUleb(data, posRef);
                    if (codeOff == 0) continue;
                    DexTarget hit = inspectFilterMethod(data, buf, strOff, typeOff, protoOff, mthOff,
                            mthSize, classIdx, mid, codeOff, hiddenStrIdx);
                    if (hit != null) return hit;
                }
            }
        }
        return null;
    }

    private static DexTarget inspectFilterMethod(byte[] data, ByteBuffer buf,
            int strOff, int typeOff, int protoOff, int mthOff, int mthSize,
            int classIdx, int mid, int codeOff, int hiddenStrIdx) {
        int insnsSize = buf.getInt(codeOff + 12);
        int insnsOff = codeOff + 16;
        int pos = 0;
        boolean hasHiddenStr = false;
        int boolIntStrCallee = -1;
        while (pos < insnsSize) {
            int u0 = buf.getShort(insnsOff + pos * 2) & 0xffff;
            int op = u0 & 0xff;
            if (u0 == 0x0100) {
                if (pos + 2 > insnsSize) break;
                int sz = buf.getShort(insnsOff + (pos + 1) * 2) & 0xffff;
                pos += sz * 2 + 4;
                continue;
            } else if (u0 == 0x0200) {
                if (pos + 2 > insnsSize) break;
                int sz = buf.getShort(insnsOff + (pos + 1) * 2) & 0xffff;
                pos += sz * 4 + 2;
                continue;
            } else if (u0 == 0x0300) {
                if (pos + 4 > insnsSize) break;
                int ew = buf.getShort(insnsOff + (pos + 1) * 2) & 0xffff;
                long sz = buf.getInt(insnsOff + (pos + 2) * 2) & 0xffffffffL;
                long advance = (sz * ew + 1L) / 2L + 4L;
                if (advance <= 0 || pos + advance > insnsSize) break;
                pos += (int) advance;
                continue;
            }
            if ((op == 0x1a && pos + 1 < insnsSize
                    && (buf.getShort(insnsOff + (pos + 1) * 2) & 0xffff) == hiddenStrIdx)
                    || (op == 0x1b && pos + 2 < insnsSize
                    && buf.getInt(insnsOff + (pos + 1) * 2) == hiddenStrIdx)) {
                hasHiddenStr = true;
            } else if (boolIntStrCallee < 0
                    && ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78))) {
                int callee = buf.getShort(insnsOff + (pos + 1) * 2) & 0xffff;
                if (callee < mthSize && isIntStringBoolProto(data, buf, strOff, typeOff, protoOff, mthOff, callee)) {
                    int calleeClsIdx = buf.getShort(mthOff + callee * 8) & 0xffff;
                    String desc = readDexType(data, buf, strOff, typeOff, calleeClsIdx);
                    if (!desc.startsWith("Ljava/") && !desc.startsWith("Landroid/")) {
                        boolIntStrCallee = callee;
                    }
                }
            }
            if (hasHiddenStr && boolIntStrCallee >= 0) {
                int calleeBase = mthOff + boolIntStrCallee * 8;
                int calleeClsIdx = buf.getShort(calleeBase) & 0xffff;
                int calleeNameIdx = buf.getInt(calleeBase + 4);
                int filterNameIdx = buf.getInt(mthOff + mid * 8 + 4);
                return new DexTarget(
                        descriptorToClassName(readDexType(data, buf, strOff, typeOff, classIdx)),
                        readDexString(data, buf, strOff, filterNameIdx),
                        descriptorToClassName(readDexType(data, buf, strOff, typeOff, calleeClsIdx)),
                        readDexString(data, buf, strOff, calleeNameIdx));
            }
            pos += opcodeLength(op);
        }
        return null;
    }

    private static boolean isIntStringBoolProto(byte[] data, ByteBuffer buf,
            int strOff, int typeOff, int protoOff, int mthOff, int methodIdx) {
        int protoIdx = buf.getShort(mthOff + methodIdx * 8 + 2) & 0xffff;
        int pBase = protoOff + protoIdx * 12;
        int retTypeIdx = buf.getInt(pBase + 4);
        if (!"Z".equals(readDexType(data, buf, strOff, typeOff, retTypeIdx))) return false;
        int paramsOff = buf.getInt(pBase + 8);
        if (paramsOff == 0) return false;
        if (buf.getInt(paramsOff) != 2) return false;
        int p0 = buf.getShort(paramsOff + 4) & 0xffff;
        int p1 = buf.getShort(paramsOff + 6) & 0xffff;
        return "I".equals(readDexType(data, buf, strOff, typeOff, p0))
                && "Ljava/lang/String;".equals(readDexType(data, buf, strOff, typeOff, p1));
    }

    private static String readDexType(byte[] data, ByteBuffer buf, int strOff, int typeOff, int typeIdx) {
        return readDexString(data, buf, strOff, buf.getInt(typeOff + typeIdx * 4));
    }

    private static String readDexString(byte[] data, ByteBuffer buf, int strOff, int strIdx) {
        int off = buf.getInt(strOff + strIdx * 4);
        int[] p = new int[]{off};
        readUleb(data, p);
        int start = p[0];
        int end = start;
        while (end < data.length && data[end] != 0) end++;
        return new String(data, start, end - start, StandardCharsets.UTF_8);
    }

    private static int readUleb(byte[] data, int[] posRef) {
        int result = 0;
        int shift = 0;
        int p = posRef[0];
        while (true) {
            int b = data[p++] & 0xff;
            result |= (b & 0x7f) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        posRef[0] = p;
        return result;
    }

    private static String descriptorToClassName(String desc) {
        if (desc.startsWith("L") && desc.endsWith(";")) {
            return desc.substring(1, desc.length() - 1).replace('/', '.');
        }
        return desc;
    }

    private static int opcodeLength(int op) {
        if (op == 0x18) return 5;
        if (op == 0xfa || op == 0xfb) return 4;
        if ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)
                || op == 0xfc || op == 0xfd
                || op == 0x03 || op == 0x06 || op == 0x09 || op == 0x14 || op == 0x17
                || op == 0x1b || op == 0x24 || op == 0x25 || op == 0x26
                || op == 0x2a || op == 0x2b || op == 0x2c) return 3;
        if ((op >= 0x44 && op <= 0x6d) || (op >= 0x90 && op <= 0xaf)
                || (op >= 0xd0 && op <= 0xe2) || (op >= 0x2d && op <= 0x3d)
                || op == 0x02 || op == 0x05 || op == 0x08 || op == 0x13 || op == 0x15
                || op == 0x16 || op == 0x19 || op == 0x1a || op == 0x1c || op == 0x1f
                || op == 0x20 || op == 0x22 || op == 0x23 || op == 0x29
                || op == 0xfe || op == 0xff) return 2;
        return 1;
    }

    private RecentsHiddenAppsHooks() {}
}
