package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.CAMERA_STYLE_DEFAULT;
import static com.rikumi.colorosmod.XposedInit.CAMERA_STYLE_DISABLED;
import static com.rikumi.colorosmod.XposedInit.CAMERA_STYLE_ENABLED;
import static com.rikumi.colorosmod.XposedInit.KEY_CAMERA_FIND_LIGHT_STYLE;
import static com.rikumi.colorosmod.XposedInit.KEY_CAMERA_HASSELBLAD_ORANGE_UI;
import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readIntCached;

import android.content.pm.ApplicationInfo;

import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Tri-state toggles for Oplus Camera UI texture/blur light style and Hasselblad orange UI / shutter style.
 * Uses fingerprint-cached DEX bytecode discovery (zero hardcoded obfuscated names across updates),
 * zero-IPC RemotePreferences snapshot reads, beforeHookedMethod short-circuiting to avoid CameraConfig
 * ConditionVariable stalls, and targeted ART deoptimization for AOT-compiled shutter/UI hot callers.
 */
public final class CameraHooks {
    private static final String CACHE_FILE_NAME = "colorosmod_camera_targets_v1.txt";

    // Stable feature/property keys embedded in DeviceUtil#isCrossWindowBlurEnabled()
    private static final String BLUR_CONFIG_KEY = "com.oplus.camera.support.cross.window.blur";
    private static final String BLUR_PROP_KEY = "oplus.camera.cross.window.blur.support";

    // Stable feature key + log tag embedded in CameraVendorTagConfig#isHasselbladStyle()
    private static final String HASSELBLAD_CONFIG_KEY = "com.oplus.use.hasselblad.style.support";
    private static final String HASSELBLAD_LOG_MARKER = "isHasselbladStyle";

    // Stable shutter color key in MainShutterButtonUtil (deoptimized when Hasselblad override is active)
    private static final String SHUTTER_HASSELBLAD_COLOR = "button_color_inside_hasselblad";

    private static final AtomicBoolean sHooked = new AtomicBoolean(false);

    private CameraHooks() {}

    static final class ResolvedTargets {
        String blurClass;
        String blurMethod;
        String hasselClass;
        String hasselMethod;
        String shutterUtilClass;

        boolean hasAnyTarget() {
            return (blurClass != null && blurMethod != null)
                    || (hasselClass != null && hasselMethod != null);
        }

        boolean isComplete() {
            return blurClass != null && blurMethod != null
                    && hasselClass != null && hasselMethod != null
                    && shutterUtilClass != null;
        }
    }

    public static void hookCameraEarly(ClassLoader loader, ApplicationInfo appInfo) {
        install(loader, appInfo);
    }

    public static void hookCamera(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null) return;
        install(lpparam.classLoader, lpparam.appInfo);
    }

    private static void install(ClassLoader loader, ApplicationInfo appInfo) {
        if (loader == null || !sHooked.compareAndSet(false, true)) return;
        try {
            long startMs = System.currentTimeMillis();
            ResolvedTargets targets = resolveTargets(appInfo);
            if (targets == null || !targets.hasAnyTarget()) {
                log("HOOK FAIL camera: unable to locate blur/hasselblad targets");
                return;
            }

            boolean blurHooked = false;
            boolean hasselHooked = false;

            if (targets.blurClass != null && targets.blurMethod != null) {
                Method m = findStaticBooleanNoArg(loader, targets.blurClass, targets.blurMethod);
                if (m != null) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            applyTriState(param, KEY_CAMERA_FIND_LIGHT_STYLE);
                        }
                    });
                    blurHooked = true;
                }
            }

            if (targets.hasselClass != null && targets.hasselMethod != null) {
                Method m = findStaticBooleanNoArg(loader, targets.hasselClass, targets.hasselMethod);
                if (m != null) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            applyTriState(param, KEY_CAMERA_HASSELBLAD_ORANGE_UI);
                        }
                    });
                    hasselHooked = true;
                }
            }

            int blurStyle = readIntCached(KEY_CAMERA_FIND_LIGHT_STYLE, CAMERA_STYLE_DEFAULT);
            int hasselStyle = readIntCached(KEY_CAMERA_HASSELBLAD_ORANGE_UI, CAMERA_STYLE_DEFAULT);
            int deoptCount = 0;
            if (blurStyle != CAMERA_STYLE_DEFAULT || hasselStyle != CAMERA_STYLE_DEFAULT) {
                deoptCount = deoptimizeHotCallers(loader, targets, blurStyle != CAMERA_STYLE_DEFAULT,
                        hasselStyle != CAMERA_STYLE_DEFAULT);
            }

            long elapsedMs = System.currentTimeMillis() - startMs;
            log("HOOK OK camera blur=" + (blurHooked ? targets.blurClass + "#" + targets.blurMethod : "none")
                    + " hassel=" + (hasselHooked ? targets.hasselClass + "#" + targets.hasselMethod : "none")
                    + " deopt=" + deoptCount + " (" + elapsedMs + "ms)");
        } catch (Throwable t) {
            log("HOOK FAIL camera: " + t);
        }
    }

    private static void applyTriState(XC_MethodHook.MethodHookParam param, String key) {
        int style = readIntCached(key, CAMERA_STYLE_DEFAULT);
        if (style == CAMERA_STYLE_ENABLED) {
            param.setResult(Boolean.TRUE);
        } else if (style == CAMERA_STYLE_DISABLED) {
            param.setResult(Boolean.FALSE);
        }
    }

    private static int deoptimizeHotCallers(ClassLoader loader, ResolvedTargets targets,
            boolean blurOverride, boolean hasselOverride) {
        List<String> classes = new ArrayList<>();
        classes.add("com.oplus.camera.control.MainShutterButton");
        classes.add("com.oplus.camera.control.ShutterButton");
        if (hasselOverride && targets.shutterUtilClass != null) {
            classes.add(targets.shutterUtilClass);
        }
        if (blurOverride) {
            classes.add("com.oplus.camera.ui.newsetting.container.CameraMenuContainerBottom");
            classes.add("com.oplus.camera.ui.newsetting.container.CameraMenuContainerTopRight");
            classes.add("com.oplus.camera.ui.newsetting.container.CameraMenuContainerExpandTopGroup");
            classes.add("com.oplus.camera.ui.newsetting.container.CameraMenuContainerExpandTopSingle");
            classes.add("com.oplus.camera.widget.LightBgLottieAnimationView");
            classes.add("com.oplus.camera.common.view.ShadowRelativeLayout");
            classes.add("com.oplus.camera.common.view.BottomEffectContainer");
        }
        int count = 0;
        for (String name : classes) {
            try {
                // initialize=false avoids triggering <clinit> prematurely.
                Class<?> cls = Class.forName(name, false, loader);
                for (Method m : cls.getDeclaredMethods()) {
                    int mods = m.getModifiers();
                    if (Modifier.isAbstract(mods) || Modifier.isNative(mods)) continue;
                    XposedBridge.deoptimize(m);
                    count++;
                }
            } catch (Throwable ignored) {
            }
        }
        return count;
    }

    private static Method findStaticBooleanNoArg(ClassLoader loader, String className, String methodName) {
        try {
            Class<?> cls = Class.forName(className, false, loader);
            Method m = cls.getDeclaredMethod(methodName);
            if (Modifier.isStatic(m.getModifiers()) && m.getReturnType() == boolean.class) {
                return m;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ResolvedTargets resolveTargets(ApplicationInfo appInfo) {
        String apkPath = appInfo != null ? appInfo.sourceDir : null;
        if (apkPath == null || apkPath.isEmpty()) return null;
        File apkFile = new File(apkPath);
        if (!apkFile.isFile()) return null;
        String fingerprint = apkPath + "|" + apkFile.lastModified() + "|" + apkFile.length();

        File cacheFile = cacheFileFor(appInfo);
        ResolvedTargets cached = readCache(cacheFile, fingerprint);
        if (cached != null && cached.hasAnyTarget()) {
            return cached;
        }

        ResolvedTargets discovered = scanApkForTargets(apkPath);
        if (discovered != null && discovered.hasAnyTarget()) {
            writeCache(cacheFile, fingerprint, discovered);
        }
        return discovered;
    }

    private static File cacheFileFor(ApplicationInfo appInfo) {
        if (appInfo == null || appInfo.dataDir == null || appInfo.dataDir.isEmpty()) return null;
        File dir = new File(appInfo.dataDir, "code_cache");
        if (!dir.isDirectory() && !dir.mkdirs()) return null;
        return new File(dir, CACHE_FILE_NAME);
    }

    private static ResolvedTargets readCache(File file, String expectedFingerprint) {
        if (file == null || !file.isFile()) return null;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[1024];
            int n = in.read(buf);
            if (n <= 0) return null;
            String content = new String(buf, 0, n, StandardCharsets.UTF_8);
            String[] lines = content.split("\n");
            if (lines.length < 3 || !expectedFingerprint.equals(lines[0].trim())) return null;
            ResolvedTargets t = new ResolvedTargets();
            String[] blur = splitPair(lines[1].trim());
            if (blur != null) {
                t.blurClass = blur[0];
                t.blurMethod = blur[1];
            }
            String[] hassel = splitPair(lines[2].trim());
            if (hassel != null) {
                t.hasselClass = hassel[0];
                t.hasselMethod = hassel[1];
            }
            if (lines.length >= 4) {
                String su = lines[3].trim();
                if (!su.isEmpty()) t.shutterUtilClass = su;
            }
            return t;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeCache(File file, String fingerprint, ResolvedTargets targets) {
        if (file == null) return;
        String payload = fingerprint + "\n"
                + formatPair(targets.blurClass, targets.blurMethod) + "\n"
                + formatPair(targets.hasselClass, targets.hasselMethod) + "\n"
                + (targets.shutterUtilClass != null ? targets.shutterUtilClass : "") + "\n";
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(payload.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    private static String formatPair(String cls, String method) {
        return (cls != null && method != null) ? (cls + "#" + method) : "";
    }

    private static String[] splitPair(String line) {
        int idx = line.indexOf('#');
        if (idx <= 0 || idx >= line.length() - 1) return null;
        return new String[]{line.substring(0, idx), line.substring(idx + 1)};
    }

    static ResolvedTargets scanApkForTargets(String apkPath) {
        ResolvedTargets result = new ResolvedTargets();
        byte[] blurConfigBytes = BLUR_CONFIG_KEY.getBytes(StandardCharsets.UTF_8);
        byte[] blurPropBytes = BLUR_PROP_KEY.getBytes(StandardCharsets.UTF_8);
        byte[] hasselConfigBytes = HASSELBLAD_CONFIG_KEY.getBytes(StandardCharsets.UTF_8);
        byte[] hasselMarkerBytes = HASSELBLAD_LOG_MARKER.getBytes(StandardCharsets.UTF_8);
        byte[] shutterColorBytes = SHUTTER_HASSELBLAD_COLOR.getBytes(StandardCharsets.UTF_8);

        try (ZipFile zip = new ZipFile(apkPath)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements() && !result.isComplete()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("classes") || !name.endsWith(".dex")) continue;

                byte[] dex = readEntry(zip, entry);
                boolean mayHaveBlur = (result.blurClass == null)
                        && (containsBytes(dex, blurConfigBytes) || containsBytes(dex, blurPropBytes));
                boolean mayHaveHassel = (result.hasselClass == null)
                        && containsBytes(dex, hasselConfigBytes)
                        && containsBytes(dex, hasselMarkerBytes);
                boolean mayHaveShutterUtil = (result.shutterUtilClass == null)
                        && containsBytes(dex, shutterColorBytes);
                if (!mayHaveBlur && !mayHaveHassel && !mayHaveShutterUtil) continue;

                inspectDex(dex, mayHaveBlur, mayHaveHassel, mayHaveShutterUtil, result);
            }
        } catch (Throwable t) {
            log("Camera DEX scan failed: " + t);
        }
        return result;
    }

    private static void inspectDex(byte[] dex, boolean seekBlur, boolean seekHassel,
            boolean seekShutterUtil, ResolvedTargets out) {
        if (dex.length < 112) return;
        ByteBuffer buf = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN);
        int stringIdsSize = buf.getInt(56);
        int stringIdsOff = buf.getInt(60);
        int typeIdsSize = buf.getInt(64);
        int typeIdsOff = buf.getInt(68);
        int protoIdsSize = buf.getInt(72);
        int protoIdsOff = buf.getInt(76);
        int methodIdsSize = buf.getInt(88);
        int methodIdsOff = buf.getInt(92);
        int classDefsSize = buf.getInt(96);
        int classDefsOff = buf.getInt(100);

        int blurConfigSid = -1;
        int blurPropSid = -1;
        int hasselConfigSid = -1;
        int shutterColorSid = -1;
        List<Integer> hasselMarkerSids = seekHassel ? new ArrayList<>() : null;

        for (int i = 0; i < stringIdsSize; i++) {
            String s = readString(dex, buf, stringIdsOff, i);
            if (seekBlur) {
                if (blurConfigSid < 0 && BLUR_CONFIG_KEY.equals(s)) blurConfigSid = i;
                else if (blurPropSid < 0 && BLUR_PROP_KEY.equals(s)) blurPropSid = i;
            }
            if (seekHassel) {
                if (hasselConfigSid < 0 && HASSELBLAD_CONFIG_KEY.equals(s)) hasselConfigSid = i;
                else if (s.contains(HASSELBLAD_LOG_MARKER)) hasselMarkerSids.add(i);
            }
            if (seekShutterUtil && shutterColorSid < 0 && SHUTTER_HASSELBLAD_COLOR.equals(s)) {
                shutterColorSid = i;
            }
        }

        boolean doBlur = seekBlur && (blurConfigSid >= 0 || blurPropSid >= 0);
        boolean doHassel = seekHassel && hasselConfigSid >= 0 && !hasselMarkerSids.isEmpty();
        boolean doShutterUtil = seekShutterUtil && shutterColorSid >= 0;
        if (!doBlur && !doHassel && !doShutterUtil) return;

        // Precompute proto_ids for "()Z" (no-arg returning boolean) and "()Ljava/lang/String;"
        boolean[] isNoArgBoolProto = new boolean[protoIdsSize];
        boolean[] isNoArgStringProto = new boolean[protoIdsSize];
        for (int p = 0; p < protoIdsSize; p++) {
            int pOff = protoIdsOff + p * 12;
            int retTypeIdx = buf.getInt(pOff + 4);
            int paramsOff = buf.getInt(pOff + 8);
            if (paramsOff != 0) continue;
            if (retTypeIdx >= 0 && retTypeIdx < typeIdsSize) {
                String ret = readType(dex, buf, stringIdsOff, typeIdsOff, retTypeIdx);
                if ("Z".equals(ret)) isNoArgBoolProto[p] = true;
                else if ("Ljava/lang/String;".equals(ret)) isNoArgStringProto[p] = true;
            }
        }

        for (int i = 0; i < classDefsSize; i++) {
            int base = classDefsOff + i * 32;
            int clsTypeIdx = buf.getInt(base);
            int classDataOff = buf.getInt(base + 24);
            if (classDataOff == 0) continue;

            int[] pos = new int[]{classDataOff};
            int staticFields = readUleb128(dex, pos);
            int instanceFields = readUleb128(dex, pos);
            int directMethods = readUleb128(dex, pos);
            int virtualMethods = readUleb128(dex, pos);
            for (int f = 0; f < staticFields + instanceFields; f++) {
                readUleb128(dex, pos);
                readUleb128(dex, pos);
            }

            int methodIdx = 0;
            for (int m = 0; m < directMethods; m++) {
                methodIdx += readUleb128(dex, pos);
                int accessFlags = readUleb128(dex, pos);
                int codeOff = readUleb128(dex, pos);
                if (codeOff == 0 || (accessFlags & 0x0008) == 0) continue; // ACC_STATIC
                if (methodIdx < 0 || methodIdx >= methodIdsSize) continue;

                int protoIdx = buf.getShort(methodIdsOff + methodIdx * 8 + 2) & 0xFFFF;
                boolean noArgBool = protoIdx < isNoArgBoolProto.length && isNoArgBoolProto[protoIdx];
                boolean noArgStr = protoIdx < isNoArgStringProto.length && isNoArgStringProto[protoIdx];
                if (!noArgBool && !(doShutterUtil && noArgStr)) continue;

                int insnsSize = buf.getInt(codeOff + 12);
                int insnsOff = codeOff + 16;

                if (doBlur && noArgBool && out.blurClass == null) {
                    if (codeUsesString(buf, insnsOff, insnsSize, blurConfigSid)
                            || codeUsesString(buf, insnsOff, insnsSize, blurPropSid)) {
                        String cls = descriptorToClassName(readType(dex, buf, stringIdsOff, typeIdsOff, clsTypeIdx));
                        String mn = readString(dex, buf, stringIdsOff, buf.getInt(methodIdsOff + methodIdx * 8 + 4));
                        out.blurClass = cls;
                        out.blurMethod = mn;
                    }
                }

                if (doHassel && noArgBool && out.hasselClass == null) {
                    if (codeUsesString(buf, insnsOff, insnsSize, hasselConfigSid)
                            && codeUsesAnyString(buf, insnsOff, insnsSize, hasselMarkerSids)) {
                        String cls = descriptorToClassName(readType(dex, buf, stringIdsOff, typeIdsOff, clsTypeIdx));
                        String mn = readString(dex, buf, stringIdsOff, buf.getInt(methodIdsOff + methodIdx * 8 + 4));
                        out.hasselClass = cls;
                        out.hasselMethod = mn;
                    }
                }

                if (doShutterUtil && noArgStr && out.shutterUtilClass == null) {
                    if (codeUsesString(buf, insnsOff, insnsSize, shutterColorSid)) {
                        out.shutterUtilClass = descriptorToClassName(
                                readType(dex, buf, stringIdsOff, typeIdsOff, clsTypeIdx));
                    }
                }
            }
            // No need to inspect virtual methods since all three targets are static.
            if (out.isComplete()) return;
        }
    }

    private static boolean codeUsesString(ByteBuffer buf, int insnsOff, int insnsSize, int targetSid) {
        if (targetSid < 0) return false;
        for (int k = 0; k < insnsSize - 1; k++) {
            int word = buf.getShort(insnsOff + k * 2) & 0xFFFF;
            int op = word & 0xFF;
            if (op == 0x1A) { // const-string vAA, string@BBBB
                int sid = buf.getShort(insnsOff + (k + 1) * 2) & 0xFFFF;
                if (sid == targetSid) return true;
            } else if (op == 0x1B && k + 2 < insnsSize) { // const-string/jumbo
                int lo = buf.getShort(insnsOff + (k + 1) * 2) & 0xFFFF;
                int hi = buf.getShort(insnsOff + (k + 2) * 2) & 0xFFFF;
                if ((lo | (hi << 16)) == targetSid) return true;
            }
        }
        return false;
    }

    private static boolean codeUsesAnyString(ByteBuffer buf, int insnsOff, int insnsSize, List<Integer> targetSids) {
        if (targetSids == null || targetSids.isEmpty()) return false;
        for (int k = 0; k < insnsSize - 1; k++) {
            int word = buf.getShort(insnsOff + k * 2) & 0xFFFF;
            int op = word & 0xFF;
            int sid = -1;
            if (op == 0x1A) {
                sid = buf.getShort(insnsOff + (k + 1) * 2) & 0xFFFF;
            } else if (op == 0x1B && k + 2 < insnsSize) {
                int lo = buf.getShort(insnsOff + (k + 1) * 2) & 0xFFFF;
                int hi = buf.getShort(insnsOff + (k + 2) * 2) & 0xFFFF;
                sid = lo | (hi << 16);
            }
            if (sid >= 0) {
                for (int i = 0; i < targetSids.size(); i++) {
                    if (targetSids.get(i) == sid) return true;
                }
            }
        }
        return false;
    }

    private static byte[] readEntry(ZipFile zip, ZipEntry entry) throws Exception {
        int size = entry.getSize() > 0 && entry.getSize() < Integer.MAX_VALUE ? (int) entry.getSize() : 65536;
        ByteArrayOutputStream out = new ByteArrayOutputStream(size);
        byte[] buf = new byte[16384];
        try (InputStream in = zip.getInputStream(entry)) {
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static boolean containsBytes(byte[] haystack, byte[] needle) {
        int max = haystack.length - needle.length;
        byte first = needle[0];
        outer:
        for (int i = 0; i <= max; i++) {
            if (haystack[i] != first) continue;
            for (int j = 1; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    private static String readType(byte[] dex, ByteBuffer buf, int stringIdsOff, int typeIdsOff, int typeIdx) {
        int descSid = buf.getInt(typeIdsOff + typeIdx * 4);
        return readString(dex, buf, stringIdsOff, descSid);
    }

    private static String readString(byte[] dex, ByteBuffer buf, int stringIdsOff, int sid) {
        int off = buf.getInt(stringIdsOff + sid * 4);
        int[] pos = new int[]{off};
        readUleb128(dex, pos); // utf16_size
        int start = pos[0];
        int end = start;
        while (end < dex.length && dex[end] != 0) end++;
        return new String(dex, start, end - start, StandardCharsets.UTF_8);
    }

    private static int readUleb128(byte[] dex, int[] pos) {
        int result = 0;
        int shift = 0;
        while (true) {
            int b = dex[pos[0]++] & 0xFF;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return result;
            shift += 7;
        }
    }

    private static String descriptorToClassName(String desc) {
        if (desc.startsWith("L") && desc.endsWith(";")) {
            return desc.substring(1, desc.length() - 1).replace('/', '.');
        }
        return desc;
    }
}
