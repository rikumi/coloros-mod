package com.rikumi.colorosmod.hooks;

import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class NotificationLayoutCompat {
    private static final ConcurrentHashMap<Class<?>, Set<String>> FIELD_NAMES = new ConcurrentHashMap<>();
    static void stateValue(Object state, String method, float value) {
        if (android.os.Build.VERSION.SDK_INT >= 37)
            XposedHelpers.callMethod(state, method, value, "ColorOSMod.notificationLayout");
        else XposedHelpers.callMethod(state, method, value);
    }
    static boolean hasField(Class<?> owner, String name) {
        // 此查询会随通知布局逐帧调用。新版已删除的字段不能每帧通过异常探测，
        // 按运行时类型一次收集继承链，同时缓存存在和不存在的结果。
        return FIELD_NAMES.computeIfAbsent(owner, type -> {
            Set<String> names = new HashSet<>();
            for (Class<?> current = type; current != null; current = current.getSuperclass())
                for (var field : current.getDeclaredFields()) names.add(field.getName());
            return names;
        }).contains(name);
    }

    static void optionalHook(Class<?> owner, String name, Object... args) {
        for (var method : owner.getDeclaredMethods()) {
            if (!method.getName().equals(name)) continue;
            XposedHelpers.findAndHookMethod(owner, name, args);
            return;
        }
    }
}
