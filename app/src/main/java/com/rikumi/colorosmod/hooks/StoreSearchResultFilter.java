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

    // CardTemplateType: search banner/carousel/commercialization and download-recommend templates.
    private static final Set<Integer> AD_CARD_CODES = Set.of(
            122,   // LIST_BANNERN
            165,   // APP_BANNER
            182,   // DOWNLOAD_RECOMMEND_APP_SCROLL_CARD ("大家还安装了" horizontal scroll card)
            471,   // SEARCH_COMMERCIALIZATION_3SMALL_IMAGE
            472,   // TNTERACT_BANNER_CARD
            473,   // MULTIGRAPH_BANNER
            7064,  // Wide-screen/tablet dynamically inserted download-recommend card
            40015, // TNTERACT_BANNER_THREE_IMAGE_CARD
            40017, // SEARCH_COMMERCIALIZATION_3_TEXT
            40075  // LIST_TIME_BANNNER_CARD (search top ad carousel)
    );

    // CardDto fields used by DownRecommendCardProcessor / DetailBackRecommendCardProcessor / d64
    // to fetch and expand post-install ("大家还安装了") or detail-back recommendation cards.
    private static final Set<String> CARD_CONTEXT_REC_FIELDS = Set.of(
            "appContextPath",
            "contextPath",
            "detailBackRecommendPath"
    );

    // CardDto.ext keys (CardApiConstants) that trigger post-install recommendations.
    private static final Set<String> CARD_CONTEXT_REC_EXT_KEYS = Set.of(
            "key_download_recommend_url",
            "c_download_need_recommend",
            "key_show_download_recommend_app_id"
    );

    // cx9 label ids that render R.string.label_ad ("广告" / "Ad").
    // Do NOT include 1030 ("精选") or 1031 ("发现"), which are non-ad editorial tags.
    private static final Set<Integer> AD_LABEL_IDS = Set.of(1018, 1019, 1020);

    // cx9 label ids rendered in orange gradient (tag_yellow_start -> tag_yellow_end):
    // 1005 ("特权"), 1012 ("积分"), 1023 ("限免").
    private static final Set<Integer> ORANGE_LABEL_IDS = Set.of(1005, 1012, 1023);

    // ResourceDto.ext keys that render the orange coin reward tag ("+XX" + coin icon).
    private static final Set<String> COIN_REWARD_EXT_KEYS = Set.of("coin_amount", "coin_sign");

    // CardTemplateType.LINKED_TITLE (SearchCompensateCard): "没有合适的？反馈给我们" divider
    // separating direct search results from unrelated fallback recommendations below it.
    private static final int COMPENSATE_DIVIDER_CODE = 210;

    static final class FilterResult {
        final List<Object> cards;
        final boolean compensateReached;

        FilterResult(List<Object> cards, boolean compensateReached) {
            this.cards = cards;
            this.compensateReached = compensateReached;
        }
    }

    static List<Object> filter(List<?> cards) throws ReflectiveOperationException {
        return filterBatch(cards).cards;
    }

    static FilterResult filterBatch(List<?> cards) throws ReflectiveOperationException {
        ArrayList<Object> result = new ArrayList<>();
        if (cards == null) return new FilterResult(result, false);
        for (Object card : cards) {
            if (card != null && isCompensateDividerCard(card)) {
                return new FilterResult(result, true);
            }
            Object cleaned = filterCard(card);
            if (cleaned != null) result.add(cleaned);
        }
        return new FilterResult(result, false);
    }

    static Object filterCard(Object card) throws ReflectiveOperationException {
        if (card == null || isAdCard(card) || isCompensateDividerCard(card)) return null;
        return cleanCard(card);
    }

    static boolean containsCompensateDivider(List<?> cards) throws ReflectiveOperationException {
        if (cards == null) return false;
        for (Object card : cards) {
            if (card != null && isCompensateDividerCard(card)) return true;
        }
        return false;
    }

    static boolean isCompensateDividerCard(Object card) throws ReflectiveOperationException {
        if (card == null) return false;
        if (kind(card, "LinkedTitleCardDto")) return true;
        Integer code = intField(card, "code");
        if (code != null && code == COMPENSATE_DIVIDER_CODE) return true;
        Integer origCode = intField(card, "origCode");
        return origCode != null && origCode == COMPENSATE_DIVIDER_CODE;
    }

    private static boolean isAdCard(Object card) throws ReflectiveOperationException {
        for (Class<?> c = card.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            if (AD_CARD_TYPES.contains(c.getSimpleName())) return true;
        }
        Integer code = intField(card, "code");
        if (code != null && AD_CARD_CODES.contains(code)) return true;
        Integer origCode = intField(card, "origCode");
        if (origCode != null && AD_CARD_CODES.contains(origCode)) return true;
        Object ext = fieldValue(card, "ext");
        if (ext instanceof Map<?, ?> map) {
            Object related = map.get("c_related");
            if (related instanceof Number n && n.intValue() == 1) return true;
            if (Boolean.TRUE.equals(map.get("key_is_recommend_child_card"))) return true;
        }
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
                if (value != null && CARD_CONTEXT_REC_FIELDS.contains(field.getName())) {
                    next = null;
                } else if ("ext".equals(field.getName()) && value instanceof Map<?, ?> extMap) {
                    boolean hasRecKey = false;
                    for (String key : CARD_CONTEXT_REC_EXT_KEYS) {
                        if (extMap.containsKey(key)) {
                            hasRecKey = true;
                            break;
                        }
                    }
                    if (hasRecKey) {
                        HashMap<Object, Object> cleanedExt = new HashMap<>(extMap);
                        for (String key : CARD_CONTEXT_REC_EXT_KEYS) cleanedExt.remove(key);
                        next = cleanedExt;
                    }
                } else if (value != null && isResourceHolder(value)) {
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
        boolean clearedRecDesc = false;
        for (String name : new String[]{"description", "aiExplainDescLabelDto", "recDescription"}) {
            Field field = field(original.getClass(), name);
            if (field == null || field.get(original) == null) continue;
            if (copy == original) copy = copy(original);
            field.set(copy, null);
            clearedRecDesc = true;
        }
        if (clearedRecDesc) {
            // Do not fall back to the same recommendation text in its plain form.
            Field shortDesc = field(copy.getClass(), "shortDesc");
            if (shortDesc != null) shortDesc.set(copy, null);
        }

        // Hide non-ad orange tags to the right of app names while keeping the result entry intact.
        Field labelsField = field(original.getClass(), "labels");
        if (labelsField != null && labelsField.get(original) instanceof Collection<?> labels) {
            ArrayList<Object> keptLabels = null;
            int idx = 0;
            for (Object item : labels) {
                if (item instanceof Number n && ORANGE_LABEL_IDS.contains(n.intValue())) {
                    if (keptLabels == null) {
                        keptLabels = new ArrayList<>();
                        int j = 0;
                        for (Object prev : labels) {
                            if (j++ >= idx) break;
                            keptLabels.add(prev);
                        }
                    }
                } else if (keptLabels != null) {
                    keptLabels.add(item);
                }
                idx++;
            }
            if (keptLabels != null) {
                if (copy == original) copy = copy(original);
                labelsField.set(copy, keptLabels);
            }
        }

        Field labelDtoField = field(original.getClass(), "labelDto");
        if (labelDtoField != null) {
            Object labelDto = labelDtoField.get(original);
            if (labelDto != null && isOrangeLabelDto(labelDto)) {
                if (copy == original) copy = copy(original);
                labelDtoField.set(copy, null);
            }
        }

        Field extField = field(original.getClass(), "ext");
        if (extField != null && extField.get(original) instanceof Map<?, ?> extMap) {
            boolean hasCoinKey = false;
            for (String key : COIN_REWARD_EXT_KEYS) {
                if (extMap.containsKey(key)) {
                    hasCoinKey = true;
                    break;
                }
            }
            if (hasCoinKey) {
                HashMap<Object, Object> cleanedExt = new HashMap<>(extMap);
                for (String key : COIN_REWARD_EXT_KEYS) cleanedExt.remove(key);
                if (copy == original) copy = copy(original);
                extField.set(copy, cleanedExt);
            }
        }
        return copy;
    }

    private static boolean isOrangeLabelDto(Object labelDto) throws ReflectiveOperationException {
        Integer type = intField(labelDto, "type");
        if (type != null && ORANGE_LABEL_IDS.contains(type)) return true;
        String color = stringFieldOrGetter(labelDto, "color", "getColor");
        return isOrangeColorHex(color);
    }

    private static String stringFieldOrGetter(Object target, String fieldName, String getterName)
            throws ReflectiveOperationException {
        Object val = fieldValue(target, fieldName);
        if (val instanceof String s) return s;
        try {
            Method m = target.getClass().getMethod(getterName);
            Object r = m.invoke(target);
            if (r instanceof String s) return s;
        } catch (NoSuchMethodException ignored) {
        }
        return null;
    }

    static boolean isOrangeColorHex(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.startsWith("#")) s = s.substring(1);
        int rgb;
        try {
            if (s.length() == 6) {
                rgb = (int) Long.parseLong(s, 16);
            } else if (s.length() == 8) {
                long argb = Long.parseLong(s, 16);
                int alpha = (int) ((argb >>> 24) & 0xFF);
                if (alpha == 0) return false;
                rgb = (int) (argb & 0xFFFFFF);
            } else if (s.length() == 3) {
                int r4 = Integer.parseInt(s.substring(0, 1), 16);
                int g4 = Integer.parseInt(s.substring(1, 2), 16);
                int b4 = Integer.parseInt(s.substring(2, 3), 16);
                rgb = ((r4 * 17) << 16) | ((g4 * 17) << 8) | (b4 * 17);
            } else {
                return false;
            }
        } catch (NumberFormatException ignored) {
            return false;
        }
        float r = ((rgb >>> 16) & 0xFF) / 255f;
        float g = ((rgb >>> 8) & 0xFF) / 255f;
        float b = (rgb & 0xFF) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float delta = max - min;
        if (max < 0.45f || delta < 0.001f) return false;
        float sat = delta / max;
        if (sat < 0.35f) return false;
        float hue;
        if (max == r) {
            hue = 60f * (((g - b) / delta) % 6f);
        } else if (max == g) {
            hue = 60f * (((b - r) / delta) + 2f);
        } else {
            hue = 60f * (((r - g) / delta) + 4f);
        }
        if (hue < 0f) hue += 360f;
        return hue >= 12f && hue <= 58f;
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
