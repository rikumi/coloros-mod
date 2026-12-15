package com.rikumi.colorosmod.hooks;

import java.lang.reflect.*;
import java.util.*;

/** Filters a search-result copy, retaining the cached DTOs for the disabled setting. */
final class StoreSearchResultFilter {
    private static final Set<String> AD_CARD_TYPES = Set.of(
            "BannerCardDto",
            "GlobalBannerCardDto",
            "ListBannerCardDto",
            "ListCarouselBannerCardDto",
            "BannerResourceListCardDto",
            "CombinationCardDto"
    );

    // CardTemplateType: search banner/carousel/commercialization templates.
    private static final Set<Integer> AD_CARD_CODES = Set.of(
            122,   // LIST_BANNERN
            165,   // APP_BANNER
            471,   // SEARCH_COMMERCIALIZATION_3SMALL_IMAGE
            472,   // TNTERACT_BANNER_CARD
            473,   // MULTIGRAPH_BANNER
            40015, // TNTERACT_BANNER_THREE_IMAGE_CARD
            40017, // SEARCH_COMMERCIALIZATION_3_TEXT
            40075  // LIST_TIME_BANNNER_CARD (search top ad carousel)
    );

    // cx9 label ids that render R.string.label_ad ("广告" / "Ad").
    // Do NOT include 1030 ("精选") or 1031 ("发现"), which are non-ad editorial tags.
    private static final Set<Integer> AD_LABEL_IDS = Set.of(1018, 1019, 1020);

    static List<Object> filter(List<?> cards) throws ReflectiveOperationException {
        ArrayList<Object> result = new ArrayList<>();
        if (cards == null) return result;
        for (Object card : cards) {
            Object cleaned = filterCard(card);
            if (cleaned != null) result.add(cleaned);
        }
        return result;
    }

    static Object filterCard(Object card) throws ReflectiveOperationException {
        if (card == null || isAdCard(card)) return null;
        return cleanCard(card);
    }

    private static boolean isAdCard(Object card) throws ReflectiveOperationException {
        for (Class<?> c = card.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            if (AD_CARD_TYPES.contains(c.getSimpleName())) return true;
        }
        Integer code = intField(card, "code");
        if (code != null && AD_CARD_CODES.contains(code)) return true;
        Integer origCode = intField(card, "origCode");
        if (origCode != null && AD_CARD_CODES.contains(origCode)) return true;
        return false;
    }

    /**
     * Match only the exact signals that cause the store UI (cx9 / fn7) to render an "Ad" badge.
     * Ordinary organic search results also carry CPD attribution fields (adId, adPos, adContent,
     * distributeAdInfoDto, etc.), so those tracking fields must never be treated as ads.
     */
    private static boolean isAdResource(Object resource) throws ReflectiveOperationException {
        if (resource == null) return false;
        Object inner = unwrapResource(resource);
        if (inner == null) return false;
        Integer type = intField(inner, "type");
        if (type != null && type == 1) return true;
        if (hasAdLabel(fieldValue(inner, "labels"), fieldValue(inner, "labelDto"))) {
            return true;
        }
        Object ext = fieldValue(inner, "ext");
        if (ext instanceof Map<?, ?> map) {
            Object sponsorUrl = map.get("sponsorInfoUrl");
            if (sponsorUrl instanceof String s && !s.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static Object unwrapResource(Object obj) throws ReflectiveOperationException {
        if (kind(obj, "ResourceDto")) return obj;
        if (kind(obj, "ResourceBookingDto")) {
            Object nested = fieldValue(obj, "resource");
            if (nested != null && kind(nested, "ResourceDto")) return nested;
        }
        return null;
    }

    private static boolean hasAdLabel(Object labels, Object labelDto)
            throws ReflectiveOperationException {
        if (labels instanceof Collection<?> items) {
            for (Object item : items) {
                if (item instanceof Number n && AD_LABEL_IDS.contains(n.intValue())) return true;
            }
        }
        if (labelDto != null) {
            Integer labelType = intField(labelDto, "type");
            if (labelType != null && AD_LABEL_IDS.contains(labelType)) return true;
            Object text = fieldValue(labelDto, "text");
            if (text instanceof String s) {
                String trimmed = s.trim();
                if ("广告".equals(trimmed) || "Ad".equalsIgnoreCase(trimmed)) return true;
            }
        }
        return false;
    }

    private static Object cleanCard(Object original) throws ReflectiveOperationException {
        if (isResourceHolder(original)) {
            if (isAdResource(original)) return null;
            return kind(original, "ResourceDto") ? cleanResource(original) : cleanWrappedResource(original);
        }
        Object copy = original;
        for (Class<?> type = original.getClass(); type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                Object value = field.get(original), next = value;
                if (value != null && isResourceHolder(value)) {
                    if (isAdResource(value)) return null;
                    next = kind(value, "ResourceDto") ? cleanResource(value) : cleanWrappedResource(value);
                } else if (value != null && kind(value, "CardDto")) {
                    next = filterCard(value);
                    if (next == null) return null;
                } else if (value instanceof List<?> items) {
                    boolean containsEntry = false;
                    boolean changed = false;
                    ArrayList<Object> filtered = null;
                    for (int i = 0; i < items.size(); i++) {
                        Object item = items.get(i);
                        Object clean = item;
                        if (item != null && isResourceHolder(item)) {
                            containsEntry = true;
                            if (isAdResource(item)) {
                                if (filtered == null) filtered = new ArrayList<>(items.subList(0, i));
                                changed = true;
                                continue;
                            }
                            clean = kind(item, "ResourceDto") ? cleanResource(item) : cleanWrappedResource(item);
                        } else if (item != null && kind(item, "CardDto")) {
                            containsEntry = true;
                            clean = filterCard(item);
                            if (clean == null) {
                                if (filtered == null) filtered = new ArrayList<>(items.subList(0, i));
                                changed = true;
                                continue;
                            }
                        }
                        if (clean != item) {
                            if (filtered == null) filtered = new ArrayList<>(items.subList(0, i));
                            changed = true;
                        }
                        if (filtered != null) filtered.add(clean);
                    }
                    if (changed) {
                        if (containsEntry && filtered.isEmpty()) return null;
                        next = filtered;
                    }
                }
                if (next != value) {
                    if (copy == original) copy = copy(original);
                    field.set(copy, next);
                }
            }
        }
        return copy;
    }

    private static boolean isResourceHolder(Object obj) {
        return kind(obj, "ResourceDto") || kind(obj, "ResourceBookingDto");
    }

    private static Object cleanWrappedResource(Object original) throws ReflectiveOperationException {
        Field resField = field(original.getClass(), "resource");
        if (resField == null) return original;
        Object res = resField.get(original);
        if (res == null || !kind(res, "ResourceDto")) return original;
        Object cleaned = cleanResource(res);
        if (cleaned == res) return original;
        Object copy = copy(original);
        resField.set(copy, cleaned);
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

    private static Object fieldValue(Object target, String name) throws ReflectiveOperationException {
        Field f = field(target.getClass(), name);
        return f == null ? null : f.get(target);
    }

    private static Integer intField(Object target, String name) throws ReflectiveOperationException {
        Object v = fieldValue(target, name);
        return v instanceof Number n ? n.intValue() : null;
    }

    private static Field field(Class<?> type, String name) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try { Field field = c.getDeclaredField(name); field.setAccessible(true); return field; }
            catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private static Object copy(Object original) throws ReflectiveOperationException {
        Object copy = newInstance(original.getClass());
        for (Class<?> c = original.getClass(); c != null && c != Object.class; c = c.getSuperclass())
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true); field.set(copy, field.get(original));
            }
        return copy;
    }

    private static Object newInstance(Class<?> type) throws ReflectiveOperationException {
        try {
            Constructor<?> constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (NoSuchMethodException ignored) {
            Constructor<?>[] constructors = type.getDeclaredConstructors();
            if (constructors.length == 0) throw new NoSuchMethodException(type.getName());
            Constructor<?> chosen = constructors[0];
            for (Constructor<?> c : constructors) {
                if (c.getParameterCount() < chosen.getParameterCount()) chosen = c;
            }
            chosen.setAccessible(true);
            Class<?>[] paramTypes = chosen.getParameterTypes();
            Object[] defaults = new Object[paramTypes.length];
            for (int i = 0; i < paramTypes.length; i++) defaults[i] = defaultValue(paramTypes[i]);
            return chosen.newInstance(defaults);
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return Boolean.FALSE;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == char.class) return '\0';
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    private static boolean kind(Object object, String name) {
        for (Class<?> c = object.getClass(); c != null && c != Object.class; c = c.getSuperclass())
            if (c.getSimpleName().equals(name)) return true;
        return false;
    }

    private StoreSearchResultFilter() {}
}
