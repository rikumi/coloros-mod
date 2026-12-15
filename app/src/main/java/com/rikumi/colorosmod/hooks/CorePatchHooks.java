package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBool;

import android.annotation.SuppressLint;
import android.content.pm.ApplicationInfo;
import android.content.pm.Signature;
import android.graphics.Point;
import android.os.Build;
import com.rikumi.colorosmod.xposed.XposedBridge;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Core Patch N (safe baseline subset) hooks running inside system_server:
 * 1. Allow app downgrade installation.
 * 2. Disable install / overwrite / shared-user signature verification.
 * 3. Disable Play Protect verification agent & Android developer verification.
 */
@SuppressLint({"PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi"})
public final class CorePatchHooks {
    public static final String KEY_BYPASS_DOWNGRADE = "corepatch_bypass_downgrade_enabled";
    public static final String KEY_BYPASS_SIGNATURE = "corepatch_bypass_signature_enabled";
    public static final String KEY_DISABLE_VERIFICATION_AGENT = "corepatch_disable_verification_agent_enabled";

    private static final int INSTALL_DISABLE_VERIFICATION = 0x00080000;
    private static final int PARSE_FAILED_NO_CERTIFICATES = -103;
    private static final String FALLBACK_SIGNATURE =
            "308203c6308202aea003020102021426d148b7c65944abcf3a683b4c3dd3b139c4ec85300d06092a864886f70d01010b05003074310b3009060355040613025553311330110603550408130a43616c69666f726e6961311630140603550407130d4d6f756e7461696e205669657731143012060355040a130b476f6f676c6520496e632e3110300e060355040b1307416e64726f69643110300e06035504031307416e64726f6964301e170d3139303130323138353233385a170d3439303130323138353233385a3074310b3009060355040613025553311330110603550408130a43616c69666f726e6961311630140603550407130d4d6f756e7461696e205669657731143012060355040a130b476f6f676c6520496e632e3110300e060355040b1307416e64726f69643110300e06035504031307416e64726f696430820122300d06092a864886f70d01010105000382010f003082010a028201010087fcde48d9beaeba37b733a397ae586fb42b6c3f4ce758dc3ef1327754a049b58f738664ece587994f1c6362f98c9be5fe82c72177260c390781f74a10a8a6f05a6b5ca0c7c5826e15526d8d7f0e74f2170064896b0cf32634a388e1a975ed6bab10744d9b371cba85069834bf098f1de0205cdee8e715759d302a64d248067a15b9beea11b61305e367ac71b1a898bf2eec7342109c9c5813a579d8a1b3e6a3fe290ea82e27fdba748a663f73cca5807cff1e4ad6f3ccca7c02945926a47279d1159599d4ecf01c9d0b62e385c6320a7a1e4ddc9833f237e814b34024b9ad108a5b00786ea15593a50ca7987cbbdc203c096eed5ff4bf8a63d27d33ecc963990203010001a350304e300c0603551d13040530030101ff301d0603551d0e04160414a361efb002034d596c3a60ad7b0332012a16aee3301f0603551d23041830168014a361efb002034d596c3a60ad7b0332012a16aee3300d06092a864886f70d01010b0500038201010022ccb684a7a8706f3ee7c81d6750fd662bf39f84805862040b625ddf378eeefae5a4f1f283deea61a3c7f8e7963fd745415153a531912b82b596e7409287ba26fb80cedba18f22ae3d987466e1fdd88e440402b2ea2819db5392cadee501350e81b8791675ea1a2ed7ef7696dff273f13fb742bb9625fa12ce9c2cb0b7b3d94b21792f1252b1d9e4f7012cb341b62ff556e6864b40927e942065d8f0f51273fcda979b8832dd5562c79acf719de6be5aee2a85f89265b071bf38339e2d31041bc501d5e0c034ab1cd9c64353b10ee70b49274093d13f733eb9d3543140814c72f8e003f301c7a00b1872cc008ad55e26df2e8f07441002c4bcb7dc746745f0db";

    private static volatile long sFieldOffsetOffset = -1L;

    private CorePatchHooks() {}

    public static void hook(ClassLoader loader) {
        installPackageManagerServiceUtilsHooks(loader);
        installLegacyPackageManagerServiceHooks(loader);
        installScanPackageUtilsHooks(loader);
        installReconcilePackageUtilsHooks(loader);
        installKeySetManagerServiceHooks(loader);
        installSigningDetailsHooks(loader);
        installSharedUserSettingHooks(loader);
        installApkSignatureVerifierHooks(loader);
        installApkSigningBlockUtilsHooks(loader);
        installStrictJarVerifierHooks(loader);
        installMessageDigestHooks(loader);
        installVerificationAgentHooks(loader);
        installDeveloperVerificationHooks(loader);
        log("HOOK OK system_server CorePatch safe baseline hooks");
    }

    private static Class<?> findClassIfExists(ClassLoader loader, String name) {
        try {
            return loader.loadClass(name);
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }

    private static void installPackageManagerServiceUtilsHooks(ClassLoader loader) {
        try {
            Class<?> clazz = loader.loadClass("com.android.server.pm.PackageManagerServiceUtils");
            for (Method method : clazz.getDeclaredMethods()) {
                if ("verifySignatures".equals(method.getName()) && method.getReturnType() == boolean.class) {
                    XposedBridge.hookChain(method, chain -> {
                        if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                            return Boolean.FALSE;
                        }
                        return chain.proceed();
                    });
                    break;
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                for (Method method : clazz.getDeclaredMethods()) {
                    if ("checkDowngrade".equals(method.getName()) && method.getReturnType() == void.class) {
                        Class<?>[] params = method.getParameterTypes();
                        if (params.length > 0 && "android.content.pm.PackageInfoLite".equals(params[params.length - 1].getName())) {
                            XposedBridge.hookChain(method, chain -> {
                                if (readBool(KEY_BYPASS_DOWNGRADE, false)) {
                                    return null;
                                }
                                return chain.proceed();
                            });
                        }
                    } else if ("canJoinSharedUserId".equals(method.getName())) {
                        XposedBridge.deoptimize(method);
                    }
                }
            }
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch PackageManagerServiceUtils: " + t);
        }
    }

    private static void installLegacyPackageManagerServiceHooks(ClassLoader loader) {
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.S_V2) return;
        try {
            Class<?> clazz = loader.loadClass("com.android.server.pm.PackageManagerService");
            for (Method method : clazz.getDeclaredMethods()) {
                if ("checkDowngrade".equals(method.getName()) && method.getReturnType() == void.class) {
                    XposedBridge.hookChain(method, chain -> {
                        if (readBool(KEY_BYPASS_DOWNGRADE, false)) {
                            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                                Object before = chain.getArg(0);
                                if (before != null) {
                                    try {
                                        Field vc = before.getClass().getDeclaredField("mVersionCode");
                                        Field vcMajor = before.getClass().getDeclaredField("mVersionCodeMajor");
                                        vc.setAccessible(true);
                                        vcMajor.setAccessible(true);
                                        vc.setInt(before, 0);
                                        vcMajor.setInt(before, 0);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                            return null;
                        }
                        return chain.proceed();
                    });
                } else if ("isVerificationEnabled".equals(method.getName())) {
                    XposedBridge.hookChain(method, chain -> {
                        if (readBool(KEY_DISABLE_VERIFICATION_AGENT, false)) {
                            return Boolean.FALSE;
                        }
                        return chain.proceed();
                    });
                }
            }
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch legacy PackageManagerService: " + t);
        }
    }

    private static void installScanPackageUtilsHooks(ClassLoader loader) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        try {
            Class<?> clazz = loader.loadClass("com.android.server.pm.ScanPackageUtils");
            for (Method method : clazz.getDeclaredMethods()) {
                if ("assertMinSignatureSchemeIsValid".equals(method.getName())) {
                    XposedBridge.hookChain(method, chain -> {
                        if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                            return null;
                        }
                        return chain.proceed();
                    });
                    break;
                }
            }
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch ScanPackageUtils: " + t);
        }
    }

    private static void installReconcilePackageUtilsHooks(ClassLoader loader) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        try {
            Class<?> clazz = loader.loadClass("com.android.server.pm.ReconcilePackageUtils");
            Field allowField = null;
            for (Field field : clazz.getDeclaredFields()) {
                if ("ALLOW_NON_PRELOADS_SYSTEM_SHAREDUIDS".equals(field.getName())) {
                    allowField = field;
                    break;
                }
            }
            final Field targetField = allowField;
            final boolean originalValue;
            if (targetField != null) {
                targetField.setAccessible(true);
                originalValue = targetField.getBoolean(null);
                if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                    setStaticBoolean(targetField, true);
                }
            } else {
                originalValue = false;
            }

            for (Method method : clazz.getDeclaredMethods()) {
                if ("reconcilePackages".equals(method.getName())) {
                    XposedBridge.deoptimize(method);
                    if (targetField != null) {
                        XposedBridge.hookChain(method, chain -> {
                            try {
                                boolean want = readBool(KEY_BYPASS_SIGNATURE, false) || originalValue;
                                if (targetField.getBoolean(null) != want) {
                                    setStaticBoolean(targetField, want);
                                }
                            } catch (Throwable ignored) {
                            }
                            return chain.proceed();
                        });
                    }
                    break;
                }
            }
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch ReconcilePackageUtils: " + t);
        }
    }

    private static void installKeySetManagerServiceHooks(ClassLoader loader) {
        try {
            Class<?> clazz = loader.loadClass("com.android.server.pm.KeySetManagerService");
            final ThreadLocal<Boolean> shouldBypass = new ThreadLocal<>();

            for (Method method : clazz.getDeclaredMethods()) {
                if ("shouldCheckUpgradeKeySetLocked".equals(method.getName()) && method.getReturnType() == boolean.class) {
                    XposedBridge.hookChain(method, chain -> {
                        if (readBool(KEY_BYPASS_SIGNATURE, false) && isInInstallStack()) {
                            shouldBypass.set(Boolean.TRUE);
                            return Boolean.TRUE;
                        }
                        shouldBypass.set(Boolean.FALSE);
                        return chain.proceed();
                    });
                } else if ("checkUpgradeKeySetLocked".equals(method.getName()) && method.getReturnType() == boolean.class) {
                    XposedBridge.hookChain(method, chain -> {
                        if (readBool(KEY_BYPASS_SIGNATURE, false) && Boolean.TRUE.equals(shouldBypass.get())) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    });
                }
            }
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch KeySetManagerService: " + t);
        }
    }

    private static boolean isInInstallStack() {
        for (StackTraceElement el : Thread.currentThread().getStackTrace()) {
            String name = el.getMethodName();
            if ("preparePackage".equals(name)
                    || "reconcileInstallPackages".equals(name)
                    || "preparePackageLI".equals(name)
                    || "installPackageLI".equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static void installSigningDetailsHooks(ClassLoader loader) {
        try {
            Class<?> signingDetailsClazz = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? loader.loadClass("android.content.pm.SigningDetails")
                    : loader.loadClass("android.content.pm.PackageParser$SigningDetails");

            Method checkCapability = signingDetailsClazz.getDeclaredMethod("checkCapability", signingDetailsClazz, int.class);
            XposedBridge.hookChain(checkCapability, chain -> {
                if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                    int flags = (Integer) chain.getArg(1);
                    if (flags != 4 && flags != 16) {
                        return Boolean.TRUE;
                    }
                }
                return chain.proceed();
            });

            Method checkCapabilityRecover = signingDetailsClazz.getDeclaredMethod("checkCapabilityRecover", signingDetailsClazz, int.class);
            XposedBridge.hookChain(checkCapabilityRecover, chain -> {
                if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                    int flags = (Integer) chain.getArg(1);
                    if (flags != 4 && flags != 16) {
                        return Boolean.TRUE;
                    }
                }
                return chain.proceed();
            });

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Method hasCommonAncestor = signingDetailsClazz.getDeclaredMethod("hasCommonAncestor", signingDetailsClazz);
                XposedBridge.hookChain(hasCommonAncestor, chain -> {
                    if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                        for (StackTraceElement el : Thread.currentThread().getStackTrace()) {
                            if ("verifySignatures".equals(el.getMethodName())) {
                                return Boolean.TRUE;
                            }
                        }
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch SigningDetails: " + t);
        }
    }

    private static void installSharedUserSettingHooks(ClassLoader loader) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        try {
            Class<?> sharedUserClazz = loader.loadClass("com.android.server.pm.SharedUserSetting");
            final Field uidFlagsField = sharedUserClazz.getDeclaredField("uidFlags");
            uidFlagsField.setAccessible(true);

            Field packagesField = null;
            for (Field f : sharedUserClazz.getDeclaredFields()) {
                if ("packages".equals(f.getName()) || "mPackages".equals(f.getName())) {
                    packagesField = f;
                    break;
                }
            }
            if (packagesField == null) return;
            packagesField.setAccessible(true);
            final Field finalPackagesField = packagesField;

            Class<?> packageSignaturesClazz = loader.loadClass("com.android.server.pm.PackageSignatures");
            Field signingDetailsField = packageSignaturesClazz.getDeclaredField("mSigningDetails");
            signingDetailsField.setAccessible(true);
            Class<?> signingDetailsClazz = signingDetailsField.getType();

            Method checkCapabilityMethod = signingDetailsClazz.getDeclaredMethod("checkCapability", signingDetailsClazz, int.class);
            final XposedInterface.Invoker<?, Method> checkCapabilityInvoker =
                    XposedBridge.getOriginInvoker(checkCapabilityMethod);

            final Method mergeLineageWithMethod = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? signingDetailsClazz.getDeclaredMethod("mergeLineageWith", signingDetailsClazz, int.class)
                    : signingDetailsClazz.getDeclaredMethod("mergeLineageWith", signingDetailsClazz);
            mergeLineageWithMethod.setAccessible(true);

            Method removePackageMethod = null;
            Method addPackageMethod = null;
            for (Method m : sharedUserClazz.getDeclaredMethods()) {
                if (removePackageMethod == null && "removePackage".equals(m.getName())) removePackageMethod = m;
                if (addPackageMethod == null && "addPackage".equals(m.getName())) addPackageMethod = m;
            }

            if (removePackageMethod != null) {
                XposedBridge.hookChain(removePackageMethod, chain -> {
                    if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                        try {
                            Object self = chain.getThisObject();
                            Object toRemove = chain.getArg(0);
                            if (self != null && toRemove != null) {
                                int uidFlags = uidFlagsField.getInt(self);
                                if ((uidFlags & ApplicationInfo.FLAG_SYSTEM) == 0) {
                                    reconcileSharedUserSignatures(self, toRemove, finalPackagesField,
                                            checkCapabilityInvoker, mergeLineageWithMethod);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    return chain.proceed();
                });
            }

            if (addPackageMethod != null) {
                XposedBridge.hookChain(addPackageMethod, chain -> {
                    Object res = chain.proceed();
                    if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                        try {
                            Object self = chain.getThisObject();
                            if (self != null) {
                                int uidFlags = uidFlagsField.getInt(self);
                                if ((uidFlags & ApplicationInfo.FLAG_SYSTEM) == 0) {
                                    reconcileSharedUserSignatures(self, null, finalPackagesField,
                                            checkCapabilityInvoker, mergeLineageWithMethod);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    return res;
                });
            }
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch SharedUserSetting: " + t);
        }
    }

    private static void reconcileSharedUserSignatures(Object sharedUser,
                                                      Object excludedPackage,
                                                      Field packagesField,
                                                      XposedInterface.Invoker<?, Method> checkCapabilityInvoker,
                                                      Method mergeLineageWithMethod) throws Throwable {
        Object sharedUserSig = getSigningDetails(sharedUser);
        if (sharedUserSig == null) return;
        Object rawPackages = packagesField.get(sharedUser);
        if (rawPackages == null) return;
        Object storage = getPackageStorage(rawPackages);
        Method sizeMethod = findMethodByName(storage.getClass(), "size");
        Method valueAtMethod = findMethodByName(storage.getClass(), "valueAt");
        if (sizeMethod == null || valueAtMethod == null) return;
        int pkgSize = (Integer) sizeMethod.invoke(storage);
        if (pkgSize == 0) return;

        boolean removedMatched = excludedPackage == null;
        Object newSignatures = null;
        for (int i = 0; i < pkgSize; i++) {
            Object pkg = valueAtMethod.invoke(storage, i);
            if (pkg == null) continue;
            if (excludedPackage != null && pkg.equals(excludedPackage)) {
                removedMatched = true;
                continue;
            }
            Object pkgSig = getSigningDetails(pkg);
            if (pkgSig == null) continue;
            boolean b1 = Boolean.TRUE.equals(checkCapabilityInvoker.invoke(pkgSig, sharedUserSig, 0));
            boolean b2 = Boolean.TRUE.equals(checkCapabilityInvoker.invoke(sharedUserSig, pkgSig, 0));
            if (b1 || b2) return;
            if (newSignatures == null) {
                newSignatures = pkgSig;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                newSignatures = mergeLineageWithMethod.invoke(newSignatures, pkgSig, 2);
            } else {
                newSignatures = mergeLineageWithMethod.invoke(newSignatures, pkgSig);
            }
        }
        if (removedMatched && newSignatures != null) {
            setSigningDetails(sharedUser, newSignatures);
        }
    }

    private static Method findMethodByName(Class<?> clazz, String name) {
        for (Method m : clazz.getDeclaredMethods()) {
            if (name.equals(m.getName())) {
                m.setAccessible(true);
                return m;
            }
        }
        for (Method m : clazz.getMethods()) {
            if (name.equals(m.getName())) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    private static Object getPackageStorage(Object packagesSettings) {
        try {
            Field storageField = packagesSettings.getClass().getDeclaredField("mStorage");
            storageField.setAccessible(true);
            Object storage = storageField.get(packagesSettings);
            return storage != null ? storage : packagesSettings;
        } catch (Throwable ignored) {
            return packagesSettings;
        }
    }

    private static Field findSignaturesField(Class<?> clazz) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField("signatures");
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static Object getSigningDetails(Object pkgOrSharedUser) {
        try {
            Field signaturesField = findSignaturesField(pkgOrSharedUser.getClass());
            if (signaturesField == null) return null;
            Object signatures = signaturesField.get(pkgOrSharedUser);
            if (signatures == null) return null;
            Field sdField = signatures.getClass().getDeclaredField("mSigningDetails");
            sdField.setAccessible(true);
            return sdField.get(signatures);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void setSigningDetails(Object pkgOrSharedUser, Object signingDetails) {
        try {
            Field signaturesField = findSignaturesField(pkgOrSharedUser.getClass());
            if (signaturesField == null) return;
            Object signatures = signaturesField.get(pkgOrSharedUser);
            if (signatures == null) return;
            Field sdField = signatures.getClass().getDeclaredField("mSigningDetails");
            sdField.setAccessible(true);
            sdField.set(signatures, signingDetails);
        } catch (Throwable ignored) {
        }
    }

    private static void installApkSignatureVerifierHooks(ClassLoader loader) {
        try {
            Class<?> verifierClazz = loader.loadClass("android.util.apk.ApkSignatureVerifier");
            Class<?> signingDetailsClazz = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? loader.loadClass("android.content.pm.SigningDetails")
                    : loader.loadClass("android.content.pm.PackageParser$SigningDetails");

            Constructor<?> signingDetailsCtor = null;
            for (Constructor<?> c : signingDetailsClazz.getDeclaredConstructors()) {
                Class<?>[] pt = c.getParameterTypes();
                if (pt.length == 2 && pt[0].getComponentType() == Signature.class && pt[1] == int.class) {
                    c.setAccessible(true);
                    signingDetailsCtor = c;
                    break;
                }
            }
            if (signingDetailsCtor == null) return;
            final Constructor<?> finalSigningDetailsCtor = signingDetailsCtor;

            final Class<?> pkgParserExceptionClazz = loader.loadClass("android.content.pm.PackageParser$PackageParserException");
            final Field errorField = pkgParserExceptionClazz.getDeclaredField("error");
            errorField.setAccessible(true);

            final Class<?> strictJarFileClazz = loader.loadClass("android.util.jar.StrictJarFile");
            final Constructor<?> strictJarFileCtor = strictJarFileClazz.getDeclaredConstructor(String.class, boolean.class, boolean.class);
            strictJarFileCtor.setAccessible(true);
            final Method findEntryMethod = strictJarFileClazz.getDeclaredMethod("findEntry", String.class);
            findEntryMethod.setAccessible(true);
            final Method closeMethod = strictJarFileClazz.getDeclaredMethod("close");
            closeMethod.setAccessible(true);

            Method convertToSignatures = null;
            for (Method m : verifierClazz.getDeclaredMethods()) {
                if ("convertToSignatures".equals(m.getName()) && m.getParameterCount() == 1) {
                    m.setAccessible(true);
                    convertToSignatures = m;
                    break;
                }
            }
            final Method finalConvertToSignatures = convertToSignatures;

            final Class<?> parseResultClazz = findClassIfExists(loader, "android.content.pm.parsing.result.ParseResult");
            final Method parseResultIsError = parseResultClazz != null ? parseResultClazz.getMethod("isError") : null;
            final Method parseResultGetErrorCode = parseResultClazz != null ? parseResultClazz.getMethod("getErrorCode") : null;
            final Method parseResultGetResult = parseResultClazz != null ? parseResultClazz.getMethod("getResult") : null;

            Class<?> sdWithDigestsClazz = findClassIfExists(loader, "android.util.apk.ApkSignatureVerifier$SigningDetailsWithDigests");
            Constructor<?> sdWithDigestsCtor = null;
            if (sdWithDigestsClazz != null) {
                sdWithDigestsCtor = sdWithDigestsClazz.getDeclaredConstructor(signingDetailsClazz, Map.class);
                sdWithDigestsCtor.setAccessible(true);
            }
            final Constructor<?> finalSdWithDigestsCtor = sdWithDigestsCtor;

            for (Method verifyV1Method : verifierClazz.getDeclaredMethods()) {
                if (!"verifyV1Signature".equals(verifyV1Method.getName())) continue;
                final int apkPathIndex = Arrays.asList(verifyV1Method.getParameterTypes()).indexOf(String.class);
                if (apkPathIndex < 0) continue;
                final boolean returnsParseResult = parseResultClazz != null && verifyV1Method.getReturnType() == parseResultClazz;

                XposedBridge.hookChain(verifyV1Method, chain -> {
                    Object result = null;
                    Throwable thrown = null;
                    try {
                        result = chain.proceed();
                    } catch (Throwable t) {
                        thrown = t;
                    }

                    if (!readBool(KEY_BYPASS_SIGNATURE, false)) {
                        if (thrown != null) throw thrown;
                        return result;
                    }

                    Integer parseError = null;
                    if (thrown == null && returnsParseResult && result != null
                            && Boolean.TRUE.equals(parseResultIsError.invoke(result))) {
                        parseError = (Integer) parseResultGetErrorCode.invoke(result);
                    }

                    if (thrown != null || parseError != null) {
                        boolean isNoCertThrowable = false;
                        if (thrown != null) {
                            Throwable cause = thrown.getCause();
                            if (thrown.getClass() == pkgParserExceptionClazz
                                    && errorField.getInt(thrown) == PARSE_FAILED_NO_CERTIFICATES) {
                                isNoCertThrowable = true;
                            } else if (cause != null && cause.getClass() == pkgParserExceptionClazz
                                    && errorField.getInt(cause) == PARSE_FAILED_NO_CERTIFICATES) {
                                isNoCertThrowable = true;
                            }
                        }
                        boolean isNoCertParseResult = parseError != null && parseError == PARSE_FAILED_NO_CERTIFICATES;

                        if (isNoCertThrowable || isNoCertParseResult) {
                            Object signatures = null;
                            try {
                                String apkPath = (String) chain.getArg(apkPathIndex);
                                if (apkPath != null && finalConvertToSignatures != null) {
                                    Object jarFile = strictJarFileCtor.newInstance(apkPath, true, false);
                                    try {
                                        Object manifestEntry = findEntryMethod.invoke(jarFile, "AndroidManifest.xml");
                                        int expectedParamCount = parseError == null ? 2 : 3;
                                        Method loadCerts = null;
                                        for (Method m : verifierClazz.getDeclaredMethods()) {
                                            if ("loadCertificates".equals(m.getName()) && m.getParameterCount() == expectedParamCount) {
                                                m.setAccessible(true);
                                                loadCerts = m;
                                                break;
                                            }
                                        }
                                        if (loadCerts != null) {
                                            Object lastCerts;
                                            if (parseError == null) {
                                                lastCerts = loadCerts.invoke(null, jarFile, manifestEntry);
                                            } else {
                                                Object certsResult = loadCerts.invoke(null, chain.getArg(0), jarFile, manifestEntry);
                                                lastCerts = certsResult != null ? parseResultGetResult.invoke(certsResult) : null;
                                            }
                                            if (lastCerts != null) {
                                                signatures = finalConvertToSignatures.invoke(null, lastCerts);
                                            }
                                        }
                                    } finally {
                                        try {
                                            closeMethod.invoke(jarFile);
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {
                            }

                            if (signatures == null) {
                                signatures = new Signature[]{new Signature(FALLBACK_SIGNATURE)};
                            }
                            Object newResult = finalSigningDetailsCtor.newInstance(signatures, 1);
                            if (finalSdWithDigestsCtor != null) {
                                newResult = finalSdWithDigestsCtor.newInstance(newResult, null);
                            }

                            if (isNoCertThrowable) {
                                return newResult;
                            }
                            Object input = chain.getArg(0);
                            if (input != null) {
                                Method resetMethod = input.getClass().getMethod("reset");
                                Method successMethod = input.getClass().getMethod("success", Object.class);
                                resetMethod.invoke(input);
                                return successMethod.invoke(input, newResult);
                            }
                        }
                    }

                    if (thrown != null) throw thrown;
                    return result;
                });
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Method minSchemeMethod = verifierClazz.getDeclaredMethod("getMinimumSignatureSchemeVersionForTargetSdk", int.class);
                XposedBridge.hookChain(minSchemeMethod, chain -> {
                    if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                        return 0;
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch ApkSignatureVerifier: " + t);
        }
    }

    private static void installApkSigningBlockUtilsHooks(ClassLoader loader) {
        try {
            Class<?> clazz = loader.loadClass("android.util.apk.ApkSigningBlockUtils");
            for (Method method : clazz.getDeclaredMethods()) {
                if ("parseVerityDigestAndVerifySourceLength".equals(method.getName())) {
                    XposedBridge.hookChain(method, chain -> {
                        if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                            byte[] data = (byte[]) chain.getArg(0);
                            if (data != null && data.length >= 32) {
                                return Arrays.copyOfRange(data, 0, 32);
                            }
                        }
                        return chain.proceed();
                    });
                } else if ("verifyIntegrityForVerityBasedAlgorithm".equals(method.getName())) {
                    XposedBridge.hookChain(method, chain -> {
                        if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                            return null;
                        }
                        return chain.proceed();
                    });
                }
            }
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch ApkSigningBlockUtils: " + t);
        }
    }

    private static void installStrictJarVerifierHooks(ClassLoader loader) {
        try {
            Class<?> clazz = loader.loadClass("android.util.jar.StrictJarVerifier");
            for (Method method : clazz.getDeclaredMethods()) {
                if ("verifyMessageDigest".equals(method.getName()) && method.getReturnType() == boolean.class) {
                    XposedBridge.hookChain(method, chain -> {
                        if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    });
                } else if ("verify".equals(method.getName()) && method.getReturnType() == boolean.class) {
                    XposedBridge.hookChain(method, chain -> {
                        if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    });
                }
            }

            Field rollbackField = null;
            for (Field f : clazz.getDeclaredFields()) {
                if ("signatureSchemeRollbackProtectionsEnforced".equals(f.getName())) {
                    f.setAccessible(true);
                    rollbackField = f;
                    break;
                }
            }
            if (rollbackField != null && clazz.getDeclaredConstructors().length > 0) {
                final Field finalRollbackField = rollbackField;
                for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
                    XposedBridge.hookChain(ctor, chain -> {
                        Object res = chain.proceed();
                        if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                            try {
                                finalRollbackField.setBoolean(chain.getThisObject(), false);
                            } catch (Throwable ignored) {
                            }
                        }
                        return res;
                    });
                }
            }

            Class<?> pkcs7Clazz = loader.loadClass("sun.security.pkcs.PKCS7");
            Constructor<?> pkcs7Ctor = null;
            for (Constructor<?> c : pkcs7Clazz.getDeclaredConstructors()) {
                Class<?>[] pt = c.getParameterTypes();
                if (pt.length == 1 && pt[0] == byte[].class) {
                    c.setAccessible(true);
                    pkcs7Ctor = c;
                    break;
                }
            }
            Method getSignerInfos = pkcs7Clazz.getDeclaredMethod("getSignerInfos");
            getSignerInfos.setAccessible(true);
            Class<?> signerInfoClazz = loader.loadClass("sun.security.pkcs.SignerInfo");
            Method getCertificateChain = signerInfoClazz.getDeclaredMethod("getCertificateChain", pkcs7Clazz);
            getCertificateChain.setAccessible(true);

            Method verifyBytes = clazz.getDeclaredMethod("verifyBytes", byte[].class, byte[].class);
            if (pkcs7Ctor != null) {
                final Constructor<?> finalPkcs7Ctor = pkcs7Ctor;
                XposedBridge.hookChain(verifyBytes, chain -> {
                    Object result = null;
                    Throwable thrown = null;
                    try {
                        result = chain.proceed();
                    } catch (Throwable t) {
                        thrown = t;
                    }
                    if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                        try {
                            Object block = finalPkcs7Ctor.newInstance(chain.getArg(0));
                            Object[] signerInfos = (Object[]) getSignerInfos.invoke(block);
                            if (signerInfos != null && signerInfos.length > 0) {
                                @SuppressWarnings("unchecked")
                                List<Certificate> certs = (List<Certificate>) getCertificateChain.invoke(signerInfos[0], block);
                                if (certs != null) {
                                    return certs.toArray(new Certificate[0]);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    if (thrown != null) throw thrown;
                    return result;
                });
            }
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch StrictJarVerifier: " + t);
        }
    }

    private static void installMessageDigestHooks(ClassLoader loader) {
        try {
            Class<?> clazz = loader.loadClass("java.security.MessageDigest");
            Method isEqual = clazz.getDeclaredMethod("isEqual", byte[].class, byte[].class);
            XposedBridge.hookChain(isEqual, chain -> {
                if (readBool(KEY_BYPASS_SIGNATURE, false)) {
                    return Boolean.TRUE;
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch MessageDigest: " + t);
        }
    }

    private static void installVerificationAgentHooks(ClassLoader loader) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                Class<?> clazz = loader.loadClass("com.android.server.pm.VerifyingSession");
                final Field installFlagsField = clazz.getDeclaredField("mInstallFlags");
                installFlagsField.setAccessible(true);

                for (Method method : clazz.getDeclaredMethods()) {
                    if ("handleStartVerify".equals(method.getName())) {
                        XposedBridge.hookChain(method, chain -> {
                            if (readBool(KEY_DISABLE_VERIFICATION_AGENT, false)) {
                                Object session = chain.getThisObject();
                                if (session != null) {
                                    installFlagsField.setInt(session,
                                            installFlagsField.getInt(session) | INSTALL_DISABLE_VERIFICATION);
                                }
                            }
                            return chain.proceed();
                        });
                    } else if ("isAdbVerificationEnabled".equals(method.getName())
                            && method.getReturnType() == boolean.class) {
                        XposedBridge.hookChain(method, chain -> {
                            if (readBool(KEY_DISABLE_VERIFICATION_AGENT, false)) {
                                return Boolean.FALSE;
                            }
                            return chain.proceed();
                        });
                    }
                }
            } catch (Throwable t) {
                log("HOOK FAIL CorePatch VerifyingSession: " + t);
            }
        } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.TIRAMISU) {
            try {
                Class<?> clazz = loader.loadClass("com.android.server.pm.VerificationParams");
                for (Method method : clazz.getDeclaredMethods()) {
                    if ("isVerificationEnabled".equals(method.getName())) {
                        XposedBridge.hookChain(method, chain -> {
                            if (readBool(KEY_DISABLE_VERIFICATION_AGENT, false)) {
                                return Boolean.FALSE;
                            }
                            return chain.proceed();
                        });
                        break;
                    }
                }
            } catch (Throwable t) {
                log("HOOK FAIL CorePatch VerificationParams: " + t);
            }
        }
    }

    private static void installDeveloperVerificationHooks(ClassLoader loader) {
        try {
            Class<?> clazz = loader.loadClass("com.android.server.pm.PackageInstallerSession");
            Method shouldUse = null;
            for (Method method : clazz.getDeclaredMethods()) {
                if ("shouldUseVerificationService".equals(method.getName())
                        && method.getParameterCount() == 0
                        && method.getReturnType() == boolean.class) {
                    shouldUse = method;
                    break;
                }
            }
            if (shouldUse == null) return;

            for (Method method : clazz.getDeclaredMethods()) {
                if ("startDeveloperVerificationSession".equals(method.getName())) {
                    XposedBridge.deoptimize(method);
                }
            }
            XposedBridge.hookChain(shouldUse, chain -> {
                if (readBool(KEY_DISABLE_VERIFICATION_AGENT, false)) {
                    return Boolean.FALSE;
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            log("HOOK FAIL CorePatch developer verification: " + t);
        }
    }

    private static void setStaticBoolean(Field field, boolean value) throws Throwable {
        field.setAccessible(true);
        try {
            field.get(null);
        } catch (IllegalAccessException ignored) {
        }
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafeField = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafeField.setAccessible(true);
        Object unsafe = theUnsafeField.get(null);
        Method getInt = unsafeClass.getMethod("getInt", Object.class, long.class);
        Method putBoolean = unsafeClass.getMethod("putBoolean", Object.class, long.class, boolean.class);
        long fieldOffsetOffset = resolveFieldOffsetOffset(unsafeClass, unsafe, getInt);
        long offset = ((Integer) getInt.invoke(unsafe, field, fieldOffsetOffset)).longValue();
        putBoolean.invoke(unsafe, field.getDeclaringClass(), offset, value);
    }

    private static long resolveFieldOffsetOffset(Class<?> unsafeClass, Object unsafe, Method getInt) throws Throwable {
        if (sFieldOffsetOffset >= 0) return sFieldOffsetOffset;
        Method objectFieldOffset = unsafeClass.getMethod("objectFieldOffset", Field.class);
        try {
            Field offsetField = Field.class.getDeclaredField("offset");
            offsetField.setAccessible(true);
            offsetField.getInt(offsetField);
            sFieldOffsetOffset = (Long) objectFieldOffset.invoke(unsafe, offsetField);
            return sFieldOffsetOffset;
        } catch (Throwable ignored) {
        }
        Method putInt = unsafeClass.getMethod("putInt", Object.class, long.class, int.class);
        Field probe = Point.class.getDeclaredField("x");
        probe.getInt(new Point());
        int fieldOffset = ((Long) objectFieldOffset.invoke(unsafe, probe)).intValue();
        for (int offset = 8; offset < 256; offset += 4) {
            if (((Integer) getInt.invoke(unsafe, probe, (long) offset)) != fieldOffset) continue;
            int modified = ~fieldOffset;
            putInt.invoke(unsafe, probe, (long) offset, modified);
            int current = ((Long) objectFieldOffset.invoke(unsafe, probe)).intValue();
            putInt.invoke(unsafe, probe, (long) offset, fieldOffset);
            if (current == modified) {
                sFieldOffsetOffset = offset;
                return sFieldOffsetOffset;
            }
        }
        throw new NoSuchFieldException("Field.offset");
    }
}
