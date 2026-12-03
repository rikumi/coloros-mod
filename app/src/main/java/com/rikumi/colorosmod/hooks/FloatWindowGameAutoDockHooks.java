package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.KEY_FLOAT_WINDOW_KEEP_GAMES_OPEN;
import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBoolCached;

import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;

public final class FloatWindowGameAutoDockHooks {
    private FloatWindowGameAutoDockHooks() {}

    public static void hook(ClassLoader loader) {
        try {
            Class<?> controller = Class.forName("com.android.server.wm.FlexibleTaskController", false, loader);
            Class<?> task = Class.forName("com.android.server.wm.Task", false, loader);
            Field service = controller.getDeclaredField("mFlexibleWindowManagerService");
            service.setAccessible(true);
            Method taskUnderFlexible = XposedHelpers.findMethodExact(controller, "getTaskUnderFlexible", task);
            Method basePackage = XposedHelpers.findMethodExact(task, "getBasePackageName");
            Method isGame = XposedHelpers.findMethodExact(service.getType(), "isGamePkg", String.class);

            // The per-task callback is used by the automatic outside-tap path.
            // Explicit minimize gestures use a separate exit path.
            Method autoDock = null;
            for (Method method : controller.getDeclaredMethods()) {
                if (!method.getName().startsWith("lambda$hideMultiFlexibleTaskIfNeed$")
                        || method.getReturnType() != void.class
                        || !Arrays.equals(method.getParameterTypes(), new Class<?>[]{task})) continue;
                if (autoDock != null) throw new NoSuchMethodException("ambiguous game auto-dock callback");
                autoDock = method;
            }
            if (autoDock == null) throw new NoSuchMethodException("game auto-dock callback");
            XposedBridge.hookMethod(autoDock, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    Object floatingTask = param.args[0];
                    if (floatingTask == null || !readBoolCached(KEY_FLOAT_WINDOW_KEEP_GAMES_OPEN, false)) return;
                    Object manager = service.get(param.thisObject);
                    if (manager == null || !isGameTask(manager, floatingTask)) return;
                    Object mainTask = taskUnderFlexible.invoke(param.thisObject, floatingTask);
                    if (mainTask != null && isGameTask(manager, mainTask)) {
                        param.setResult(null);
                    }
                }

                private boolean isGameTask(Object manager, Object task) throws ReflectiveOperationException {
                    Object pkg = basePackage.invoke(task);
                    return pkg != null && Boolean.TRUE.equals(isGame.invoke(manager, pkg));
                }
            });
            log("HOOK OK flexible window game auto-dock");
        } catch (Throwable error) {
            log("HOOK FAIL flexible window game auto-dock: " + error);
        }
    }
}
