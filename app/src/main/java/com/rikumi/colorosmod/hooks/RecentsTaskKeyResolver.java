package com.rikumi.colorosmod.hooks;

import android.content.ComponentName;
import android.content.Intent;
import android.os.Parcel;
import android.os.Parcelable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts {@code TaskKey} metadata (package name, base component, taskId, userId) across
 * unobfuscated ColorOS 15/16 and R8-obfuscated ColorOS 17 Launcher releases without hardcoding
 * single-release obfuscated member names.
 */
final class RecentsTaskKeyResolver {
    private static final Pattern TO_STRING_ID = Pattern.compile("\\bid=(-?\\d+)\\b");
    private static final Pattern TO_STRING_USER = Pattern.compile("\\b(?:user|userId|u)=(-?\\d+)\\b");

    static final class TaskKeyInfo {
        final String packageName;
        final ComponentName baseComponent;
        final int taskId;
        final int userId;

        TaskKeyInfo(String packageName, ComponentName baseComponent, int taskId, int userId) {
            this.packageName = packageName;
            this.baseComponent = baseComponent;
            this.taskId = taskId;
            this.userId = userId;
        }
    }

    private RecentsTaskKeyResolver() {}

    static List<Object> extractTaskKeysFromView(Object taskView) {
        List<Object> keys = new ArrayList<>();
        if (taskView == null) return keys;
        Object listObj = invokeNoArg(taskView, "getAllTaskKeysIncluded");
        if (listObj instanceof List<?> list && !list.isEmpty()) {
            for (Object item : list) {
                if (item != null) keys.add(item);
            }
            return keys;
        }
        Object task = invokeNoArg(taskView, "getTask");
        Object key = extractKeyFromTask(task);
        if (key != null) keys.add(key);
        return keys;
    }

    static Object extractKeyFromTask(Object task) {
        if (task == null) return null;
        Object direct = readField(task, "key");
        if (direct != null) return direct;
        for (Class<?> c = task.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                Class<?> type = field.getType();
                if (type.isPrimitive() || type.isArray()) continue;
                if (looksLikeTaskKeyClass(type)) {
                    try {
                        field.setAccessible(true);
                        Object value = field.get(task);
                        if (value != null) return value;
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static boolean looksLikeTaskKeyClass(Class<?> type) {
        String name = type.getName();
        if (name.endsWith("TaskKey") || name.contains("$TaskKey")) return true;
        boolean hasIntent = false;
        int intFields = 0;
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                if (field.getType() == Intent.class) hasIntent = true;
                else if (field.getType() == int.class) intFields++;
            }
        }
        return hasIntent && intFields >= 2;
    }

    static TaskKeyInfo resolve(Object key) {
        if (key == null) return null;

        Intent baseIntent = findBaseIntent(key);
        ComponentName baseComponent = findBaseComponent(key, baseIntent);
        String pkg = findPackageName(key, baseComponent, baseIntent);

        Integer taskId = readIntField(key, "id");
        Integer userId = readIntField(key, "userId");

        // Fallback 1: Parcelable wire layout of AOSP TaskKey:
        // int id, int windowingMode, TypedObject(Intent) baseIntent, int userId, ...
        if (taskId == null || userId == null) {
            int[] parcelIds = readIdsFromParcel(key);
            if (parcelIds != null) {
                if (taskId == null) taskId = parcelIds[0];
                if (userId == null) userId = parcelIds[1];
            }
        }

        // Fallback 2: TaskKey#toString() ("id=123 ... user=0 ...")
        if (taskId == null || userId == null) {
            String desc = safeToString(key);
            if (desc != null) {
                if (taskId == null) taskId = parseIntPattern(TO_STRING_ID, desc);
                if (userId == null) userId = parseIntPattern(TO_STRING_USER, desc);
            }
        }

        // Fallback 3: Launcher 17.3.12 legacy obfuscated userId field "q"
        if (userId == null) {
            Integer legacyUser = readIntField(key, "q");
            if (legacyUser != null && legacyUser >= 0 && legacyUser <= 1000) {
                userId = legacyUser;
            }
        }

        if (pkg == null || pkg.isEmpty()) return null;
        return new TaskKeyInfo(
                pkg,
                baseComponent,
                taskId != null ? taskId : -1,
                userId != null ? userId : -1);
    }

    private static Intent findBaseIntent(Object key) {
        Object named = readField(key, "baseIntent");
        if (named instanceof Intent intent) return intent;
        for (Class<?> c = key.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                if (field.getType() == Intent.class) {
                    try {
                        field.setAccessible(true);
                        Object value = field.get(key);
                        if (value instanceof Intent intent) return intent;
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static ComponentName findBaseComponent(Object key, Intent baseIntent) {
        if (baseIntent != null && baseIntent.getComponent() != null) {
            return baseIntent.getComponent();
        }
        Object fromMethod = invokeNoArg(key, "getComponent");
        if (fromMethod instanceof ComponentName cn) return cn;
        for (Class<?> c = key.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                if (field.getType() == ComponentName.class) {
                    try {
                        field.setAccessible(true);
                        Object value = field.get(key);
                        if (value instanceof ComponentName cn) return cn;
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        for (Class<?> c = key.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0) continue;
                if (m.getReturnType() == ComponentName.class) {
                    try {
                        m.setAccessible(true);
                        Object value = m.invoke(key);
                        if (value instanceof ComponentName cn) return cn;
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static String findPackageName(Object key, ComponentName baseComponent, Intent baseIntent) {
        Object direct = invokeNoArg(key, "getPackageName");
        if (direct instanceof String s && !s.isEmpty()) return s;
        if (baseComponent != null && baseComponent.getPackageName() != null
                && !baseComponent.getPackageName().isEmpty()) {
            return baseComponent.getPackageName();
        }
        if (baseIntent != null && baseIntent.getPackage() != null
                && !baseIntent.getPackage().isEmpty()) {
            return baseIntent.getPackage();
        }
        // Launcher 17.3.12 fallback
        Object legacy = invokeNoArg(key, "e");
        if (legacy instanceof String s && !s.isEmpty()) return s;
        return null;
    }

    private static int[] readIdsFromParcel(Object key) {
        if (!(key instanceof Parcelable parcelable)) return null;
        Parcel parcel = null;
        try {
            parcel = Parcel.obtain();
            parcelable.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            int id = parcel.readInt();
            parcel.readInt(); // windowingMode
            parcel.readTypedObject(Intent.CREATOR);
            int userId = parcel.readInt();
            if (id >= 0 && userId >= 0 && userId <= 1000) {
                return new int[]{id, userId};
            }
        } catch (Throwable ignored) {
        } finally {
            if (parcel != null) {
                try { parcel.recycle(); } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    private static Object invokeNoArg(Object target, String name) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name);
                if (Modifier.isStatic(m.getModifiers())) continue;
                m.setAccessible(true);
                return m.invoke(target);
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static Object readField(Object target, String name) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static Integer readIntField(Object target, String name) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType() != int.class && f.getType() != Integer.class) continue;
                f.setAccessible(true);
                Object v = f.get(target);
                return v instanceof Integer i ? i : null;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static String safeToString(Object obj) {
        try {
            return obj.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Integer parseIntPattern(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        if (!m.find()) return null;
        try {
            return Integer.parseInt(m.group(1));
        } catch (Throwable ignored) {
            return null;
        }
    }
}
