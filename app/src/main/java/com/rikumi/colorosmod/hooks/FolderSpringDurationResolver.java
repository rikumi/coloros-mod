package com.rikumi.colorosmod.hooks;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Resolves obfuscated COUISpringAnimation / COUISpringForce members reachable from
 * {@code RtSpringAnimatorWrapper} without relying on single-release R8 names.
 */
final class FolderSpringDurationResolver {
    private static final String VIEW_CLASS_NAME = "android.view.View";
    private static final float PROBE_RESPONSE_SECONDS = 0.25f;
    private static final double EXPECTED_NATURAL_FREQ = (2.0 * Math.PI) / PROBE_RESPONSE_SECONDS;
    private static final double NATURAL_FREQ_TOLERANCE = 0.01;

    static final class ResolvedSpringAccess {
        final Constructor<?> wrapperConstructor;
        final Field springAnimationField;
        final Field springForceField;
        final Method setResponseMethod;

        ResolvedSpringAccess(
                Constructor<?> wrapperConstructor,
                Field springAnimationField,
                Field springForceField,
                Method setResponseMethod) {
            this.wrapperConstructor = wrapperConstructor;
            this.springAnimationField = springAnimationField;
            this.springForceField = springForceField;
            this.setResponseMethod = setResponseMethod;
        }

        boolean applyResponse(Object springAnimation, float responseSeconds) throws ReflectiveOperationException {
            if (springAnimation == null) return false;
            Object force = springForceField.get(springAnimation);
            if (force == null) return false;
            setResponseMethod.invoke(force, responseSeconds);
            return true;
        }

        boolean applyResponseFromWrapper(Object wrapper, float responseSeconds) throws ReflectiveOperationException {
            if (wrapper == null || springAnimationField == null) return false;
            return applyResponse(springAnimationField.get(wrapper), responseSeconds);
        }
    }

    private FolderSpringDurationResolver() {}

    static ResolvedSpringAccess resolve(Class<?> wrapperClass) {
        if (wrapperClass == null) return null;
        Constructor<?> wrapperCtor = findWrapperConstructor(wrapperClass);
        if (wrapperCtor == null) return null;
        Class<?> springAnimClass = wrapperCtor.getParameterTypes()[0];
        Field springAnimField = findFieldOfType(wrapperClass, springAnimClass);
        FieldAndMethod forceAccess = findSpringForceAccess(springAnimClass);
        if (forceAccess == null) return null;
        return new ResolvedSpringAccess(
                wrapperCtor,
                springAnimField,
                forceAccess.forceField,
                forceAccess.setResponseMethod);
    }

    static Constructor<?> findWrapperConstructor(Class<?> wrapperClass) {
        for (Constructor<?> ctor : wrapperClass.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length == 3
                    && !params[0].isPrimitive()
                    && VIEW_CLASS_NAME.equals(params[1].getName())
                    && params[2] == String.class) {
                ctor.setAccessible(true);
                return ctor;
            }
        }
        return null;
    }

    static Field findFieldOfType(Class<?> owner, Class<?> targetType) {
        for (Class<?> cur = owner; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field field : cur.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                if (field.getType() == targetType) {
                    field.setAccessible(true);
                    return field;
                }
            }
        }
        return null;
    }

    private static final class FieldAndMethod {
        final Field forceField;
        final Method setResponseMethod;

        FieldAndMethod(Field forceField, Method setResponseMethod) {
            this.forceField = forceField;
            this.setResponseMethod = setResponseMethod;
        }
    }

    private static FieldAndMethod findSpringForceAccess(Class<?> springAnimClass) {
        FieldAndMethod namedCandidate = null;
        for (Class<?> cur = springAnimClass; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field field : cur.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                Class<?> type = field.getType();
                if (!isSpringForceCandidateType(type)) continue;
                Method setResponse = resolveSetResponseMethod(type);
                if (setResponse == null) continue;
                field.setAccessible(true);
                if ("mSpring".equals(field.getName())) {
                    return new FieldAndMethod(field, setResponse);
                }
                if (namedCandidate == null) {
                    namedCandidate = new FieldAndMethod(field, setResponse);
                }
            }
        }
        return namedCandidate;
    }

    private static boolean isSpringForceCandidateType(Class<?> type) {
        if (type == null || type.isPrimitive() || type.isArray() || type.isInterface() || type.isEnum()) {
            return false;
        }
        String name = type.getName();
        return !name.startsWith("java.")
                && !name.startsWith("javax.")
                && !name.startsWith("android.")
                && !name.startsWith("androidx.");
    }

    /**
     * Identifies {@code COUISpringForce#setResponse(float)} either by explicit name or by
     * probing a fresh instance with {@code 0.25f} and verifying its natural frequency
     * {@code double} field becomes {@code 2*PI / 0.25 ≈ 25.13274} (uniquely distinguishing
     * {@code setResponse} from {@code setStiffness}, {@code setBounce}, and {@code setDampingRatio}).
     */
    static Method resolveSetResponseMethod(Class<?> forceClass) {
        if (forceClass == null) return null;
        try {
            Method explicit = forceClass.getDeclaredMethod("setResponse", float.class);
            if (!Modifier.isStatic(explicit.getModifiers())) {
                explicit.setAccessible(true);
                return explicit;
            }
        } catch (NoSuchMethodException ignored) {
        }

        Constructor<?> noArgCtor;
        try {
            noArgCtor = forceClass.getDeclaredConstructor();
            noArgCtor.setAccessible(true);
        } catch (NoSuchMethodException ignored) {
            return null;
        }

        Field[] doubleFields = collectDoubleFields(forceClass);
        if (doubleFields.length == 0) return null;

        Method matched = null;
        for (Method method : forceClass.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length != 1 || params[0] != float.class) continue;
            try {
                method.setAccessible(true);
                Object probe = noArgCtor.newInstance();
                method.invoke(probe, PROBE_RESPONSE_SECONDS);
                if (hasNaturalFrequency(probe, doubleFields)) {
                    if (matched != null) {
                        // Ambiguous match: refuse to guess.
                        return null;
                    }
                    matched = method;
                }
            } catch (Throwable ignored) {
            }
        }
        return matched;
    }

    private static Field[] collectDoubleFields(Class<?> forceClass) {
        java.util.ArrayList<Field> fields = new java.util.ArrayList<>();
        for (Class<?> cur = forceClass; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field field : cur.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                if (field.getType() == double.class) {
                    field.setAccessible(true);
                    fields.add(field);
                }
            }
        }
        return fields.toArray(new Field[0]);
    }

    private static boolean hasNaturalFrequency(Object probe, Field[] doubleFields) throws IllegalAccessException {
        for (Field field : doubleFields) {
            double val = field.getDouble(probe);
            if (Math.abs(val - EXPECTED_NATURAL_FREQ) < NATURAL_FREQ_TOLERANCE) {
                return true;
            }
        }
        return false;
    }
}
