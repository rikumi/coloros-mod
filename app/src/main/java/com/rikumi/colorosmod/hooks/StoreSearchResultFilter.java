package com.rikumi.colorosmod.hooks;

import java.lang.reflect.*;
import java.util.*;

/** Filters a search-result copy, retaining the cached DTOs for the disabled setting. */
final class StoreSearchResultFilter {
    static List<Object> filter(List<?> cards) throws ReflectiveOperationException {
        ArrayList<Object> result = new ArrayList<>();
        for (Object card : cards) {
            if (card == null || kind(card, "BannerCardDto")) continue;
            result.add(cleanCard(card));
        }
        return result;
    }
    private static Object cleanCard(Object original) throws ReflectiveOperationException {
        if (kind(original, "ResourceDto")) return cleanResource(original);
        Object copy = original;
        for (Class<?> type = original.getClass(); type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                Object value = field.get(original), next = value;
                if (value != null && kind(value, "ResourceDto")) next = cleanResource(value);
                else if (value instanceof List<?> items) {
                    ArrayList<Object> replaced = null;
                    for (int i = 0; i < items.size(); i++) {
                        Object item = items.get(i);
                        Object clean = item != null && kind(item, "ResourceDto") ? cleanResource(item) : item;
                        if (clean != item) {
                            if (replaced == null) replaced = new ArrayList<>(items);
                            replaced.set(i, clean);
                        }
                    }
                    if (replaced != null) next = replaced;
                }
                if (next != value) {
                    if (copy == original) copy = copy(original);
                    field.set(copy, next);
                }
            }
        }
        return copy;
    }
    private static Object cleanResource(Object original) throws ReflectiveOperationException {
        Object copy = original;
        for (String name : new String[]{"description", "aiExplainDescLabelDto", "recDescription"}) {
            Field field = field(original.getClass(), name);
            if (field == null || field.get(original) == null) continue;
            if (copy == original) copy = copy(original);
            field.set(copy, null);
        }
        if (copy != original) {
            // Do not fall back to the same recommendation text in its plain form.
            Field shortDesc = field(copy.getClass(), "shortDesc");
            if (shortDesc != null) shortDesc.set(copy, null);
        }
        return copy;
    }
    private static Field field(Class<?> type, String name) {
        for (Class<?> c = type; c != Object.class; c = c.getSuperclass()) {
            try { Field field = c.getDeclaredField(name); field.setAccessible(true); return field; }
            catch (NoSuchFieldException ignored) {}
        }
        return null;
    }
    private static Object copy(Object original) throws ReflectiveOperationException {
        Constructor<?> constructor = original.getClass().getDeclaredConstructor(); constructor.setAccessible(true);
        Object copy = constructor.newInstance();
        for (Class<?> c = original.getClass(); c != Object.class; c = c.getSuperclass())
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true); field.set(copy, field.get(original));
            }
        return copy;
    }
    private static boolean kind(Object object, String name) {
        for (Class<?> c = object.getClass(); c != Object.class; c = c.getSuperclass())
            if (c.getSimpleName().equals(name)) return true;
        return false;
    }
    private StoreSearchResultFilter() {}
}
