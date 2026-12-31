package com.rikumi.colorosmod;

import android.content.Context;
import android.content.res.Resources;
import android.os.Build;
import android.os.Looper;
import android.util.TypedValue;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;

/** Executed only by su/app_process. Uses OMS transactions; never edits theme settings or system files. */
public final class MonetBlackCommand {
    private static final String PREFIX = "colorosmod_monet_oled_";
    private static final String OWNER = "android";
    private record OverlayUser(Object identifier, int user) {}

    public static void main(String[] args) {
        try {
            execute(args);
            System.out.println("MONET_BLACK_OK");
            System.exit(0);
        } catch (Throwable error) {
            while (error instanceof java.lang.reflect.InvocationTargetException && error.getCause() != null) error = error.getCause();
            System.err.println("MONET_BLACK_ERROR: " + error);
            System.exit(1);
        }
    }

    static void execute(String[] args) throws Exception {
        if (args.length < 1) throw new IllegalArgumentException("Expected enable/disable/status");
        String op = args[0];
        boolean isStatus = op.equals("status");
        if (!isStatus && (args.length != 2 || !(op.equals("enable") || op.equals("disable"))))
            throw new IllegalArgumentException("Expected enable/disable and module APK");
        if (Build.VERSION.SDK_INT < 34) throw new UnsupportedOperationException("Android 14 or newer required");
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Object activityThread = thread.getMethod("systemMain").invoke(null);
        Context context = (Context) thread.getMethod("getSystemContext").invoke(activityThread);
        int user = (Integer) Class.forName("android.app.ActivityManager").getMethod("getCurrentUser").invoke(null);
        Set<Integer> users = new LinkedHashSet<>(); users.add(user);
        Object userManager = context.getSystemService(Context.USER_SERVICE);
        if (userManager != null) {
            List<?> profiles = (List<?>) userManager.getClass().getMethod("getProfiles", int.class).invoke(userManager, user);
            for (Object profile : profiles) users.add(profile.getClass().getField("id").getInt(profile));
        }
        Class<?> binder = Class.forName("android.os.IBinder");
        Object serviceBinder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "overlay");
        Class<?> serviceType = Class.forName("android.content.om.IOverlayManager");
        Object service = Class.forName("android.content.om.IOverlayManager$Stub").getMethod("asInterface", binder).invoke(null, serviceBinder);
        if (service == null) throw new IllegalStateException("Overlay service unavailable");
        Class<?> identifierType = Class.forName("android.content.om.OverlayIdentifier");
        Method getInfo = serviceType.getMethod("getOverlayInfoByIdentifier", identifierType, int.class);
        if (isStatus) {
            boolean active = false;
            for (String target : new String[]{"android", "com.android.systemui"}) {
                String name = PREFIX + (target.equals("android") ? "framework" : "systemui") + "_u" + user;
                Object identifier = identifierType.getConstructor(String.class, String.class).newInstance(OWNER, name);
                Object info = getInfo.invoke(service, identifier, user);
                if (info != null && Boolean.TRUE.equals(info.getClass().getMethod("isEnabled").invoke(info))) {
                    active = true;
                    break;
                }
            }
            System.out.println("MONET_BLACK_STATUS: " + (active ? "enabled" : "disabled"));
            return;
        }
        Class<?> transactionType = Class.forName("android.content.om.OverlayManagerTransaction");
        Class<?> transactionBuilderType = Class.forName("android.content.om.OverlayManagerTransaction$Builder");
        Object transaction = transactionBuilderType.getConstructor().newInstance();
        List<Object> identifiers = new ArrayList<>();
        List<MonetBlackPalette.Entry> palette = List.of();
        if (op.equals("enable")) {
            try (ZipFile apk = new ZipFile(args[1])) {
                String asset = "assets/monet/tuned-oled-black-" + (Build.VERSION.SDK_INT >= 35 ? "35" : "34") + ".tsv";
                if (apk.getEntry(asset) == null) throw new IllegalStateException("Built-in Monet palette missing");
                palette = MonetBlackPalette.read(new InputStreamReader(apk.getInputStream(apk.getEntry(asset)), StandardCharsets.US_ASCII));
            }
        }
        for (String target : new String[]{"android", "com.android.systemui"}) {
            String name = PREFIX + (target.equals("android") ? "framework" : "systemui") + "_u" + user;
            Object identifier = identifierType.getConstructor(String.class, String.class).newInstance(OWNER, name);
            identifiers.add(identifier);
            // Rebuild from a clean OMS registration on every apply. This also recovers
            // fabricated overlays left behind by a previous module installation.
            if (hasOverlayForAnyUser(service, getInfo, identifier, users))
                transactionBuilderType.getMethod("unregisterFabricatedOverlay", identifierType).invoke(transaction, identifier);
            if (op.equals("disable")) continue;
            Resources resources = context.getPackageManager().getResourcesForApplication(target);
            Class<?> builderType = Class.forName("android.content.om.FabricatedOverlay$Builder");
            Object overlay = builderType.getConstructor(String.class, String.class, String.class).newInstance(OWNER, name, target);
            Method put = builderType.getMethod("setResourceValue", String.class, int.class, int.class, String.class);
            int count = 0;
            for (MonetBlackPalette.Entry entry : palette) {
                if (!entry.target().equals(target)) continue;
                int id = resources.getIdentifier(entry.name(), entry.type(), target);
                // A ROM can omit tokens or inherit framework resources in SystemUI. The framework
                // overlay already handles inherited resources, so never register them twice.
                if (id == 0 || !resources.getResourcePackageName(id).equals(target)) continue;
                if (target.equals("android") && (entry.name().startsWith("settingslib_materialColor")
                        || entry.name().startsWith("materialColor") || entry.name().startsWith("customColor"))) {
                    TypedValue original = new TypedValue(); resources.getValue(id, original, false);
                    if (original.type == TypedValue.TYPE_REFERENCE) continue;
                }
                put.invoke(overlay, resources.getResourceName(id), entry.type().equals("color") ? 0x1c : 0x12,
                        entry.value(), entry.configuration());
                count++;
            }
            if (count == 0) {
                if (target.equals("android")) throw new IllegalStateException("No system Monet resources found");
                identifiers.remove(identifier);
                continue;
            }
            Object fabricated = builderType.getMethod("build").invoke(overlay);
            transactionBuilderType.getMethod("registerFabricatedOverlay", Class.forName("android.content.om.FabricatedOverlay"))
                    .invoke(transaction, fabricated);
        }
        Object built = transactionBuilderType.getMethod("build").invoke(transaction);
        serviceType.getMethod("commit", transactionType).invoke(service, built);
        List<OverlayUser> checks = new ArrayList<>();
        try {
            if (op.equals("enable")) {
                Object activation = transactionBuilderType.getConstructor().newInstance();
                for (Object identifier : identifiers) for (int profile : users) {
                    // OMS registers fabricated overlays only for users present in its settings,
                    // and ColorOS MultiApp profiles (e.g. user 999) may lack target packages like
                    // com.android.systemui (STATE_MISSING_TARGET). Skip unavailable secondary profiles.
                    Object info = getInfo.invoke(service, identifier, profile);
                    if (info == null) {
                        if (profile == user)
                            throw new IllegalStateException("System did not register Monet overlay for user " + profile);
                        continue;
                    }
                    if (profile != user && isMissingTarget(info)) continue;
                    transactionBuilderType.getMethod("setEnabled", identifierType, boolean.class, int.class)
                            .invoke(activation, identifier, true, profile);
                    checks.add(new OverlayUser(identifier, profile));
                }
                serviceType.getMethod("commit", transactionType)
                        .invoke(service, transactionBuilderType.getMethod("build").invoke(activation));
            } else {
                for (Object identifier : identifiers) for (int profile : users)
                    checks.add(new OverlayUser(identifier, profile));
            }
            for (OverlayUser check : checks) {
                Object info = getInfo.invoke(service, check.identifier(), check.user());
                if (op.equals("enable")) {
                    if (check.user() != user && (info == null || isMissingTarget(info))) continue;
                    if (info == null || !Boolean.TRUE.equals(info.getClass().getMethod("isEnabled").invoke(info)))
                        throw new IllegalStateException("System rejected Monet overlay for user " + check.user());
                } else if (info != null) throw new IllegalStateException("System did not remove Monet overlay for user " + check.user());
            }
        } catch (Throwable error) {
            if (op.equals("enable")) {
                rollbackRegisteredOverlays(service, serviceType, transactionType, transactionBuilderType,
                        identifierType, getInfo, identifiers, users);
            }
            throw error;
        }
    }

    static boolean shouldSkipSecondaryProfile(int primaryUser, int profile, Object info) {
        if (profile == primaryUser) return false;
        return info == null || isMissingTarget(info);
    }

    static boolean isMissingTarget(Object info) {
        if (info == null) return false;
        try {
            int missingState = 0;
            try {
                missingState = info.getClass().getField("STATE_MISSING_TARGET").getInt(null);
            } catch (NoSuchFieldException ignored) {}
            int state = info.getClass().getField("state").getInt(info);
            return state == missingState;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hasOverlayForAnyUser(Object service, Method getInfo, Object identifier, Set<Integer> users)
            throws Exception {
        for (int profile : users) {
            if (getInfo.invoke(service, identifier, profile) != null) return true;
        }
        return false;
    }

    private static void rollbackRegisteredOverlays(Object service, Class<?> serviceType, Class<?> transactionType,
            Class<?> transactionBuilderType, Class<?> identifierType, Method getInfo,
            List<Object> identifiers, Set<Integer> users) {
        try {
            Object rollback = transactionBuilderType.getConstructor().newInstance();
            Method unregister = transactionBuilderType.getMethod("unregisterFabricatedOverlay", identifierType);
            boolean any = false;
            for (Object identifier : identifiers) {
                if (hasOverlayForAnyUser(service, getInfo, identifier, users)) {
                    unregister.invoke(rollback, identifier);
                    any = true;
                }
            }
            if (any) {
                serviceType.getMethod("commit", transactionType)
                        .invoke(service, transactionBuilderType.getMethod("build").invoke(rollback));
            }
        } catch (Throwable ignored) {}
    }
    private MonetBlackCommand() {}
}
