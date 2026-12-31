package com.rikumi.colorosmod.hooks;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import static com.rikumi.colorosmod.XposedInit.*;

public final class StorePurificationHooks {
    private static final String DTO = "com.heytap.cdo.card.domain.dto.";
    private static final String PAGE = "com.heytap.cdo.client.cards.page.";
    private static final String MARKET = "com.heytap.market.";
    private static final String DETAIL = "com.heytap.cdo.client.detail.cn.app.tabcontent.";
    private static final String ADAPTER_KIND = "colorosmod.store.adapterKind";
    private static final String SEARCH_COMPENSATE_REACHED = "colorosmod.store.searchCompensateReached";
    private static final String VISIBLE_TABS = "colorosmod.store.visibleTabs";
    private static final String SOFTWARE_MODE = "colorosmod.store.emptySoftware";
    private static final String SOFTWARE = PAGE + "main.app.AppGroupFragment";
    private static final long INITIAL_SETTINGS_WAIT_MS = 500L;
    private static boolean attempted;
    private static boolean attachHooked;
    private static volatile boolean initialSettingsAwaited;
    private static volatile boolean tabsServedBeforeSettingsLoaded;
    private static volatile int lastAppliedTabMask = -1;
    private static WeakReference<Activity> mainTabActivity = new WeakReference<>(null);
    private static final java.util.Set<Method> navigationMethods = new java.util.HashSet<>();

    private StorePurificationHooks() {}
    // Hook callbacks may execute on the store's main thread. Never wait unboundedly for settings IPC;
    // the snapshot is triggered immediately on Application.attach with a bounded first-load wait for tabs.
    private static boolean enabled(String option) { return readBoolCached("store_" + option, false); }

    private static void ensureSettingsReadyForTabs() {
        if (isSettingsLoaded()) return;
        if (!initialSettingsAwaited) {
            initialSettingsAwaited = true;
            if (awaitInitialSettings(INITIAL_SETTINGS_WAIT_MS)) return;
        }
        if (!isSettingsLoaded()) {
            tabsServedBeforeSettingsLoaded = true;
        }
    }

    public static void onSettingsSnapshotPublished() {
        if (!tabsServedBeforeSettingsLoaded) return;
        tabsServedBeforeSettingsLoaded = false;
        if (!tabsFiltered()) return;
        Activity target = mainTabActivity.get();
        if (target == null) return;
        new Handler(Looper.getMainLooper()).post(() -> {
            Activity current = mainTabActivity.get();
            if (current == null || current.isFinishing() || current.isDestroyed()) return;
            try {
                current.recreate();
            } catch (Throwable t) {
                log("Store recreate after settings load: " + t);
            }
        });
    }

    public static void onSettingsSnapshotUpdated() {
        boolean handledByInitialLoad = tabsServedBeforeSettingsLoaded;
        onSettingsSnapshotPublished();
        if (handledByInitialLoad) return;
        int applied = lastAppliedTabMask;
        int current = currentTabMask();
        if (applied == -1 || applied == current) return;
        lastAppliedTabMask = current;
        Activity target = mainTabActivity.get();
        if (target == null) return;
        new Handler(Looper.getMainLooper()).post(() -> {
            Activity activity = mainTabActivity.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            try {
                activity.recreate();
            } catch (Throwable t) {
                log("Store recreate after settings change: " + t);
            }
        });
    }

    public static void hookStore(XC_LoadPackage.LoadPackageParam pkg) {
        Context context = currentApplication();
        if (context != null) {
            installForVersion(context, pkg.classLoader);
        } else {
            synchronized (StorePurificationHooks.class) {
                if (attachHooked) return;
                attachHooked = true;
            }
            XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Context attached = (Context) p.args[0];
                    attachAppContextAndRefresh(attached);
                    installForVersion(attached, pkg.classLoader);
                }
            });
        }
    }

    private static synchronized void installForVersion(Context context, ClassLoader cl) {
        if (attempted || !"com.heytap.market".equals(context.getPackageName())) return;
        attempted = true;
        try {
            attachAppContextAndRefresh(context);
            install(cl);
        } catch (Throwable t) { log("Store purification initialization: " + t); }
    }

    interface Action { void run(XC_MethodHook.MethodHookParam p) throws Throwable; }

    static void hook(ClassLoader cl, String type, String name, boolean before, Action action,
                             String... parameters) {
        try {
            Class<?>[] types = new Class<?>[parameters.length];
            for (int i = 0; i < types.length; i++) {
                types[i] = switch (parameters[i]) {
                    case "boolean" -> boolean.class;
                    case "int" -> int.class;
                    default -> Class.forName(parameters[i], false, cl);
                };
            }
            Method method = Class.forName(type, false, cl).getDeclaredMethod(name, types);
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                private boolean reported;
                private void apply(MethodHookParam p) {
                    try { action.run(p); }
                    catch (Throwable t) {
                        if (!reported) { reported = true; log("Store " + type + "#" + name + ": " + t); }
                    }
                }
                @Override protected void beforeHookedMethod(MethodHookParam p) { if (before) apply(p); }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!before && !p.hasThrowable()) apply(p);
                }
            });
        } catch (Throwable t) { log("Store hook unavailable " + type + "#" + name + ": " + t); }
    }

    private static void hookCompatible(ClassLoader cl, String type, String[] names, boolean before,
                                       Action action, String... parameters) {
        try {
            Class<?> target = Class.forName(type, false, cl);
            Class<?>[] types = new Class<?>[parameters.length];
            for (int i = 0; i < types.length; i++) {
                types[i] = switch (parameters[i]) {
                    case "boolean" -> boolean.class;
                    case "int" -> int.class;
                    default -> Class.forName(parameters[i], false, cl);
                };
            }
            for (String name : names) {
                try {
                    target.getDeclaredMethod(name, types);
                    hook(cl, type, name, before, action, parameters);
                    return;
                } catch (NoSuchMethodException ignored) { }
            }
            log("Store hook unavailable " + type + " methods=" + java.util.Arrays.toString(names));
        } catch (Throwable error) {
            log("Store hook lookup failed " + type + ": " + error);
        }
    }

    private static void install(ClassLoader cl) {
        installEmptySoftware(cl);
        installStyles(cl);
        // The native launch coordinator handles the no-splash branch, including slogan removal.
        hook(cl, "a.a.a.w3f", "isSupportSplash", true,
                p -> { if (enabled("block_splash")) p.setResult(false); });
        hook(cl, "a.a.a.w3f", "hasSplash", true,
                p -> { if (enabled("block_splash")) p.setResult(false); });

        hook(cl, PAGE + "main.maintab.MainTabFragment", "onViewCreated", true, p -> {
            Object host = call(p.thisObject, "getActivity");
            if (host instanceof Activity activity) {
                mainTabActivity = new WeakReference<>(activity);
            }
            ensureSettingsReadyForTabs();
        }, "android.view.View", "android.os.Bundle");

        hookTabDataPresenter(cl);

        // The old a.a.a.o9b refresh manager was removed in 26.11.3. The presenter accessor
        // below resolves the current manager instance and hooks its List-based update methods.
        tagPresenter(cl, PAGE + "main.home.HomeChosenCardAdapterPresenter", "home");
        tagPresenter(cl, MARKET + "search.core.fragment.home.SearchHomeCardAdapterPresenter", "search");
        for (String fragmentName : new String[]{
                MARKET + "search.core.fragment.result.child.SearchResultChildFragment",
                MARKET + "search.core.fragment.result.child.SearchResultCategoryChildFragment",
                MARKET + "search.core.fragment.result.child.WideScreenSearchResultDefaultChildFragment"}) {
            try {
                Class<?> results = Class.forName(fragmentName, false, cl);
                for (Method factory : results.getDeclaredMethods()) {
                    if (!factory.getReturnType().getName().equals("com.heytap.card.api.listener.CardApiRecycleViewAdapter")) continue;
                    XposedBridge.hookMethod(factory, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            if (!p.hasThrowable()) tag(p.getResult(), "search_result");
                        }
                    });
                }
            } catch (Throwable error) { log("Store search-result adapter lookup " + fragmentName + ": " + error); }
        }
        hookCardFragmentAdapter(cl);
        // These are concrete adapters; the API adapter's methods are abstract.
        for (String adapter : new String[]{"com.nearme.cards.adapter.RecyclerViewCardAdapter",
                "com.heytap.card.api.listener.CardApiRecyclerViewAdapterProxy"}) {
            hook(cl, adapter, "setPageEntity", true, p -> {
                if (p.args[0] != null && "SEARCH_PAGE".equals(String.valueOf(call(p.args[0], "getExtPageType"))))
                    tag(p.thisObject, "search_result");
            }, "com.heytap.card.api.data.PageEntity");
            hook(cl, adapter, "setExtPageType", true, p -> {
                if ("SEARCH_PAGE".equals(String.valueOf(p.args[0]))) tag(p.thisObject, "search_result");
            }, "com.heytap.card.api.constants.CardApiConstants$ExtPageType");
            hook(cl, adapter, "clearData", true, p ->
                    XposedHelpers.setAdditionalInstanceField(p.thisObject, SEARCH_COMPENSATE_REACHED, Boolean.FALSE));
            for (String method : new String[]{"setDatas", "addDataAndNotifyChanged"}) {
                boolean isReset = "setDatas".equals(method);
                hook(cl, adapter, method, true, p -> {
                    Object kind = XposedHelpers.getAdditionalInstanceField(p.thisObject, ADAPTER_KIND);
                    if ("home".equals(kind) && enabled("empty_home")) p.args[0] = new ArrayList<>();
                    else if ("search".equals(kind) && enabled("clean_search")) p.args[0] = historyOnly(list(p.args[0]));
                    else if ("search_result".equals(kind) && enabled("clean_search") && p.args[0] instanceof List<?> cards) {
                        if (isReset) {
                            XposedHelpers.setAdditionalInstanceField(p.thisObject, SEARCH_COMPENSATE_REACHED, Boolean.FALSE);
                        } else if (Boolean.TRUE.equals(
                                XposedHelpers.getAdditionalInstanceField(p.thisObject, SEARCH_COMPENSATE_REACHED))) {
                            p.args[0] = new ArrayList<>();
                            return;
                        }
                        StoreSearchResultFilter.FilterResult filtered = StoreSearchResultFilter.filterBatch(cards);
                        p.args[0] = filtered.cards;
                        if (filtered.compensateReached) {
                            XposedHelpers.setAdditionalInstanceField(p.thisObject, SEARCH_COMPENSATE_REACHED, Boolean.TRUE);
                        }
                    }
                }, "java.util.List");
            }
            hook(cl, adapter, "insertSourceData", true, p -> {
                Object kind = XposedHelpers.getAdditionalInstanceField(p.thisObject, ADAPTER_KIND);
                if ("search_result".equals(kind) && enabled("clean_search") && p.args[1] != null) {
                    if (Boolean.TRUE.equals(
                            XposedHelpers.getAdditionalInstanceField(p.thisObject, SEARCH_COMPENSATE_REACHED))
                            || StoreSearchResultFilter.isCompensateDividerCard(p.args[1])) {
                        p.setResult(null);
                        return;
                    }
                    Object cleaned = StoreSearchResultFilter.filterCard(p.args[1]);
                    if (cleaned == null) p.setResult(null);
                    else p.args[1] = cleaned;
                }
            }, "int", DTO + "CardDto");
        }
        // Stop search-result pagination once the compensate divider ("没有合适的？反馈给我们") appears,
        // so subsequent unrelated fallback recommendation pages are neither fetched nor appended.
        hook(cl, DTO + "ViewLayerWrapDto", "getIsEnd", true, p -> {
            if (!enabled("clean_search")) return;
            List<?> cards = list(call(p.thisObject, "getCards"));
            if (StoreSearchResultFilter.containsCompensateDivider(cards)) {
                p.setResult(1);
            }
        });
        // Prevent l4i/qoe from appending bottom related-word recommendation cards directly to adapter datas.
        hook(cl, "com.heytap.cdo.searchx.domain.dto.SearchResultWrapDto", "getBotRecWordDto", true, p -> {
            if (enabled("clean_search")) p.setResult(null);
        });
        for (String provider : new String[]{"search.core.recommend.a", "search.core.recommend.b"}) {
            Class<?> type = XposedHelpers.findClassIfExists(MARKET + provider, cl);
            if (type == null) continue;
            for (Method method : type.getDeclaredMethods()) {
                String name = method.getName();
                if (Modifier.isAbstract(method.getModifiers())) continue;
                if (!(name.equals("getNextRecommendInfo") || name.equals("getRecommendWordSize")
                        || name.equals("findCurrentRecommendWord") || name.equals("isValidRecommendWord"))) continue;
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        if (!enabled("clean_search")) return;
                        if (method.getReturnType() == int.class) p.setResult(0);
                        else if (method.getReturnType() == boolean.class) p.setResult(false);
                        else p.setResult(null);
                    }
                });
            }
        }

        // The final Mine render receives both online and cached results.
        hookMineRender(cl);

        // New inline recommendation result: skip before it is merged with the detail body.
        hook(cl, DETAIL + "detail.a", "ԭ", true,
                p -> { if (enabled("hide_detail_recommendations")) p.setResult(null); }, DETAIL + "detail.b");
        // Legacy separate recommendation tab: null uses its native empty/loading-complete branch.
        hook(cl, DETAIL + "recommend.TabRecommendContentView", "ޞ", true,
                p -> { if (enabled("hide_detail_recommendations")) p.args[0] = null; }, "a.a.a.sn2");

        String base = MARKET + "appmanage.core.upgrade.upgrademgr.BaseRecyclerViewDownloadFragment";
        for (String suffix : new String[]{"$e", "$f"}) {
            // 网络响应包装类在 26.10.2_CN 从 ik3 改为 nm3；按具体回调签名解析，
            // 避免缓存或网络返回的推荐及推广页脚绕过开关。
            String response = downloadResponseType(cl, base + suffix);
            if (response == null) continue;
            hook(cl, base + suffix, "Ԫ", true, p -> {
                Object fragment = owner(p.thisObject, base);
                String type = fragment.getClass().getName();
                if ((type.equals(MARKET + "appmanage.core.download.downloadmgr.DownloadManageFragment")
                        && enabled("hide_download_recommendations"))
                        || (type.equals(MARKET + "appmanage.core.upgrade.upgrademgr.recyclerview.AppUpdateFragment")
                        && enabled("hide_update_recommendations"))) p.setResult(null);
            }, response);
        }
        // 更新页最终接收的卡片包含“新的应用，新的心情”等推广区。
        // 保留原生绑定后的布局处理，仅将推荐数据置空，不影响待更新应用和忽略列表。
        hookCompatible(cl, MARKET + "appmanage.core.upgrade.upgrademgr.recyclerview.AppUpdateFragment",
                new String[]{"ĩ", "ၿ"}, true, p -> {
                    if (enabled("hide_update_recommendations")) p.args[0] = new ArrayList<>();
                }, "java.util.List");
    }

    private static void hookTabDataPresenter(ClassLoader cl) {
        String presenterName = PAGE + "struct.TabDataPresenter";
        try {
            Class<?> presenterClass = Class.forName(presenterName, false, cl);
            Method tabDataMethod = findTabDataMethod(presenterClass);
            if (tabDataMethod != null) {
                XposedBridge.hookMethod(tabDataMethod, new XC_MethodHook() {
                    private boolean reported;
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (p.hasThrowable()) return;
                        try {
                            ensureSettingsReadyForTabs();
                            lastAppliedTabMask = currentTabMask();
                            if (tabsFiltered()) p.setResult(filterTabs(p.getResult()));
                        } catch (Throwable t) {
                            if (!reported) { reported = true; log("Store TabDataPresenter tab filter: " + t); }
                        }
                    }
                });
            } else {
                log("Store hook unavailable " + presenterName + " (tab data getter)");
            }
            Method navGetter = findNavigationGetter(presenterClass);
            if (navGetter != null) {
                XposedBridge.hookMethod(navGetter, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (!p.hasThrowable()) installNavigation(p.getResult());
                    }
                });
            } else {
                log("Store hook unavailable " + presenterName + " (navigation getter)");
            }
            XposedBridge.hookAllConstructors(presenterClass, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) return;
                    try {
                        if (navGetter != null) {
                            installNavigation(navGetter.invoke(p.thisObject));
                        } else {
                            discoverNavigationFields(p.thisObject);
                        }
                    } catch (Throwable error) {
                        log("Store navigation initialization: " + error);
                    }
                }
            });
        } catch (Throwable error) {
            log("Store navigation presenter unavailable: " + error);
        }
    }

    private static Method findTabDataMethod(Class<?> presenterClass) {
        try {
            Method known = presenterClass.getDeclaredMethod("ރ");
            known.setAccessible(true);
            return known;
        } catch (NoSuchMethodException ignored) {}
        for (Method method : presenterClass.getDeclaredMethods()) {
            if (method.getParameterCount() != 0 || Modifier.isStatic(method.getModifiers())) continue;
            Class<?> ret = method.getReturnType();
            if (ret.isPrimitive() || ret == Object.class || ret == String.class) continue;
            try {
                ret.getMethod("getTabDtoList");
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }

    private static Method findNavigationGetter(Class<?> presenterClass) {
        try {
            Method known = presenterClass.getDeclaredMethod("ނ");
            known.setAccessible(true);
            return known;
        } catch (NoSuchMethodException ignored) {}
        for (Method method : presenterClass.getDeclaredMethods()) {
            if (method.getParameterCount() != 0 || Modifier.isStatic(method.getModifiers())) continue;
            Class<?> ret = method.getReturnType();
            if (ret.isPrimitive() || ret == Object.class || ret == String.class
                    || List.class.isAssignableFrom(ret)) continue;
            if (looksLikeNavigationType(ret)) {
                method.setAccessible(true);
                return method;
            }
        }
        return null;
    }

    private static boolean looksLikeNavigationType(Class<?> type) {
        for (Method m : type.getMethods()) {
            if (m.getDeclaringClass() == Object.class) continue;
            if (m.getReturnType() == void.class && m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == List.class) {
                return true;
            }
        }
        return false;
    }

    private static void discoverNavigationFields(Object presenter) {
        for (Class<?> c = presenter.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                Class<?> ft = f.getType();
                if (ft.isPrimitive() || ft == Object.class || ft == String.class
                        || List.class.isAssignableFrom(ft)) continue;
                try {
                    f.setAccessible(true);
                    Object value = f.get(presenter);
                    if (value != null && looksLikeNavigationType(value.getClass())) {
                        installNavigation(value);
                    }
                } catch (Throwable ignored) {}
            }
        }
    }

    private static void hookCardFragmentAdapter(ClassLoader cl) {
        String cardFragmentName = PAGE + "base.CardFragment";
        try {
            Class<?> cardFragment = Class.forName(cardFragmentName, false, cl);
            Method adapterMethod = null;
            try {
                adapterMethod = cardFragment.getDeclaredMethod("ຑ");
            } catch (NoSuchMethodException ignored) {
                for (Method m : cardFragment.getDeclaredMethods()) {
                    if (m.getParameterCount() != 0 || Modifier.isStatic(m.getModifiers())) continue;
                    String retName = m.getReturnType().getName();
                    if (retName.equals("com.heytap.card.api.listener.CardApiRecycleViewAdapter")
                            || retName.equals("com.nearme.cards.adapter.RecyclerViewCardAdapter")
                            || retName.equals("com.heytap.card.api.listener.CardApiRecyclerViewAdapterProxy")) {
                        adapterMethod = m;
                        break;
                    }
                }
            }
            if (adapterMethod == null) {
                log("Store hook unavailable " + cardFragmentName + " (adapter getter)");
                return;
            }
            adapterMethod.setAccessible(true);
            XposedBridge.hookMethod(adapterMethod, new XC_MethodHook() {
                private boolean reported;
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) return;
                    try {
                        String type = p.thisObject.getClass().getName();
                        if (type.equals(PAGE + "main.home.HomeChildCardFragment")) {
                            String path = resolveHomeChildRequestPath(cl, p.thisObject);
                            tag(p.getResult(), categoryPath(path) ? "category" : "home");
                        }
                    } catch (Throwable t) {
                        if (!reported) { reported = true; log("Store CardFragment adapter tag: " + t); }
                    }
                }
            });
        } catch (Throwable error) {
            log("Store CardFragment hook failed: " + error);
        }
    }

    private static String resolveHomeChildRequestPath(ClassLoader cl, Object fragment) {
        Object bundle = call(fragment, "getArguments");
        try {
            Class<?> helper = XposedHelpers.findClassIfExists("a.a.a.an2", cl);
            if (helper != null) {
                Object args = XposedHelpers.callStaticMethod(helper, "Ԩ", bundle);
                if (args != null) return (String) call(args, "getRequestPath");
            }
        } catch (Throwable ignored) {}
        if (bundle instanceof Bundle b) {
            for (String key : b.keySet()) {
                Object value = b.get(key);
                if (value instanceof String s && s.contains("/card/store/")) return s;
                if (value != null && !value.getClass().isPrimitive() && !(value instanceof CharSequence)) {
                    Method getter = XposedHelpers.findMethodExactIfExists(value.getClass(), "getRequestPath");
                    if (getter != null) {
                        try {
                            Object path = getter.invoke(value);
                            if (path instanceof String s) return s;
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
        return null;
    }

    private static void hookMineRender(ClassLoader cl) {
        String mineName = MARKET + "mine.MineFragment";
        try {
            Class<?> mineClass = Class.forName(mineName, false, cl);
            Class<?> wrapDto = Class.forName(DTO + "ViewLayerWrapDto", false, cl);
            Method renderMethod = null;
            try {
                renderMethod = mineClass.getDeclaredMethod("ࢯ", wrapDto, boolean.class);
            } catch (NoSuchMethodException ignored) {
                for (Method m : mineClass.getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers()) || m.isBridge()) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 2 && pts[0] == wrapDto && pts[1] == boolean.class) {
                        renderMethod = m;
                        break;
                    }
                }
            }
            if (renderMethod == null) {
                log("Store hook unavailable " + mineName + " (render method)");
                return;
            }
            renderMethod.setAccessible(true);
            XposedBridge.hookMethod(renderMethod, new XC_MethodHook() {
                private boolean reported;
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!mineEnabled() || p.args[0] == null) return;
                        Object original = p.args[0];
                        List<?> cards = list(call(original, "getCards"));
                        if (cards == null) return;
                        Object copy = copyDto(original);
                        call(copy, "setCards", filterMine(cards));
                        p.args[0] = copy;
                    } catch (Throwable t) {
                        if (!reported) { reported = true; log("Store MineFragment filter: " + t); }
                    }
                }
            });
        } catch (Throwable error) {
            log("Store MineFragment hook failed: " + error);
        }
    }

    private static String downloadResponseType(ClassLoader cl, String callback) {
        try {
            for (Method method : Class.forName(callback, false, cl).getDeclaredMethods()) {
                if (method.getName().equals("Ԫ") && !method.isBridge()
                        && method.getReturnType() == void.class && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] != Object.class) {
                    return method.getParameterTypes()[0].getName();
                }
            }
        } catch (Throwable error) { log("Store recommendation response lookup: " + error); }
        return null;
    }

    private static synchronized void installNavigation(Object navigation) {
        if (navigation == null) return;
        // Resolve the real navigation implementation from the presenter. Its obfuscated
        // class and method names change across store releases and cache/network paths.
        for (Method method : navigation.getClass().getMethods()) {
            if (method.getReturnType() != void.class || method.getParameterCount() != 1
                    || method.getParameterTypes()[0] != List.class || !navigationMethods.add(method)) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    ensureSettingsReadyForTabs();
                    lastAppliedTabMask = currentTabMask();
                    if (!tabsFiltered() || !(p.args[0] instanceof List<?> tabs) || tabs.isEmpty()) return;
                    if (!tabs.get(0).getClass().getName().equals("com.heytap.card.main.api.model.TabDto")) return;
                    try { p.args[0] = visibleTabs(tabs); }
                    catch (Throwable error) { log("Store navigation filter: " + error); }
                }
            });
        }
    }

    private static void installStyles(ClassLoader cl) {
        String resource = "com.heytap.cdo.common.domain.dto.ResourceDto";
        // z07 / BigImageMultiIconCard select iconUrl when gifIcon is absent.
        for (String type : new String[]{resource, "com.heytap.cdo.detail.domain.dto.detail.BaseDetailDto"}) {
            hook(cl, type, "getGifIconUrl", true,
                    p -> { if (enabled("disable_dynamic_icons")) p.setResult(null); });
        }
        // ax8 uses iconStyle=1 for app-icon entrance animation; zero is its native ordinary path.
        hook(cl, resource, "getIconStyle", true,
                p -> { if (enabled("disable_dynamic_icons")) p.setResult(0); });
        hook(cl, "com.heytap.cdo.common.domain.dto.supertheme.SuperThemeRightsDto", "getIconPendantDynamic", true,
                p -> { if (enabled("disable_dynamic_icons")) p.setResult(null); });
        // unf/gg7 clear decorations and bind ordinary app text/colors when this model is absent.
        hook(cl, resource, "getSuperThemeRights", true,
                p -> { if (enabled("disable_special_styles")) p.setResult(null); });
        hook(cl, resource, "getHighlight", true,
                p -> { if (enabled("disable_special_styles")) p.setResult(0); });
        // tyf and f14 select NORMAL only when both special and background are absent.
        hook(cl, resource, "getSpecial", true,
                p -> { if (enabled("disable_special_styles")) p.setResult(0); });
        hook(cl, resource, "getBg", true,
                p -> { if (enabled("disable_special_styles")) p.setResult(null); });
    }

    private static boolean categoryPath(String value) {
        if (value == null) return false;
        String path = Uri.parse(value).getPath();
        return "/card/store/v4/cat/app".equals(path) || "/card/store/v5/cat/app".equals(path)
                || "/card/store/v4/cat/game".equals(path) || "/card/store/v5/cat/game".equals(path);
    }

    private static boolean emptySoftware(Object fragment) {
        return SOFTWARE.equals(fragment.getClass().getName()) && enabled("empty_software");
    }

    private static void installEmptySoftware(ClassLoader cl) {
        String normal = PAGE + "main.normal.NormalGroupFragment";

        hook(cl, normal, "onViewCreated", true, p -> {
            if (!SOFTWARE.equals(p.thisObject.getClass().getName())) return;
            boolean empty = enabled("empty_software");
            Object previous = XposedHelpers.getAdditionalInstanceField(p.thisObject, SOFTWARE_MODE);
            XposedHelpers.setAdditionalInstanceField(p.thisObject, SOFTWARE_MODE, empty);
            if (!empty) {
                // A fragment may keep its instance while only its view is recreated.
                if (Boolean.TRUE.equals(previous)) {
                    Object args = call(p.thisObject, "getArguments");
                    XposedHelpers.setObjectField(p.thisObject, "ࢰ", args == null ? new Bundle() : args);
                }
                return;
            }

            XposedHelpers.setObjectField(p.thisObject, "ࢰ", new Bundle());
            Object manager = call(p.thisObject, "getChildFragmentManager");
            List<?> restored = new ArrayList<>((List<?>) call(manager, "getFragments"));
            if (!restored.isEmpty()) {
                Object transaction = call(manager, "beginTransaction");
                for (Object fragment : restored) call(transaction, "remove", fragment);
                call(transaction, "commitNowAllowingStateLoss");
            }
        }, "android.view.View", "android.os.Bundle");
        hook(cl, normal, "onViewCreated", false, p -> {
            if (!emptySoftware(p.thisObject)) return;

            for (String field : new String[]{"ࢫ", "ࢮ"}) {
                View content = (View) XposedHelpers.getObjectField(p.thisObject, field);
                content.setVisibility(View.GONE);
                if (content.getParent() instanceof ViewGroup parent) parent.removeView(content);
            }
        }, "android.view.View", "android.os.Bundle");
        hook(cl, normal, "getHeight", true, p -> {
            if (!emptySoftware(p.thisObject)) return;
            Object bar = XposedHelpers.getObjectField(p.thisObject, "ࢩ");

            p.setResult(XposedHelpers.callStaticMethod(Class.forName("a.a.a.bg", false, cl), "Ԭ", bar));
        });

        hook(cl, "com.nearme.module.ui.fragment.BaseFragment", "onResume", false, p -> {
            if (!SOFTWARE.equals(p.thisObject.getClass().getName())) return;
            Object old = XposedHelpers.getAdditionalInstanceField(p.thisObject, SOFTWARE_MODE);
            if (old instanceof Boolean previous && previous != enabled("empty_software")) {
                XposedHelpers.setAdditionalInstanceField(p.thisObject, SOFTWARE_MODE, enabled("empty_software"));
                ((Activity) call(p.thisObject, "requireActivity")).recreate();
            }
        });
    }

    private static void tagPresenter(ClassLoader cl, String name, String kind) {
        try {
            XposedBridge.hookAllConstructors(Class.forName(name, false, cl), new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!p.hasThrowable()) tag(p.args[0], kind);
                }
            });
        } catch (Throwable t) { log("Store presenter unavailable " + name + ": " + t); }
    }

    private static void tag(Object adapter, String kind) {
        if (adapter != null) XposedHelpers.setAdditionalInstanceField(adapter, ADAPTER_KIND, kind);
    }

    private static final class TabSnapshot {
        final int mask;
        final List<?> source;
        final Object copy;
        final int selected;
        TabSnapshot(int mask, List<?> source, Object copy, int selected) {
            this.mask = mask; this.source = new ArrayList<>(source); this.copy = copy; this.selected = selected;
        }
    }

    private static List<?> visibleTabs(List<?> tabs) throws Throwable {
        if (tabs == null || tabs.isEmpty()) return tabs;
        ArrayList<Object> kept = new ArrayList<>();
        Object app = null;
        for (Object tab : tabs) {
            int id = (Integer) call(tab, "getId");
            // Main-tab mode keeps only Home (10) and Mine (50); remove Software (20), Games (30), and Rankings (40).
            if (enabled("empty_software")) {
                if (id == 10 || id == 50) kept.add(tab);
                continue;
            }
            if (id == 20) app = tab;
            if ((id == 10 && enabled("hide_featured")) || (id == 30 && enabled("hide_games"))
                    || (id == 40 && enabled("hide_rank"))) continue;
            kept.add(tab);
        }
        if (kept.size() == tabs.size()) return tabs;
        if (enabled("hide_featured") && !enabled("empty_software") && app != null) { kept.remove(app); kept.add(0, app); }
        return kept;
    }

    private static int currentTabMask() {
        return (enabled("hide_featured") ? 1 : 0) | (enabled("hide_games") ? 2 : 0)
                | (enabled("hide_rank") ? 4 : 0) | (enabled("empty_software") ? 8 : 0);
    }

    private static boolean tabsFiltered() {
        return currentTabMask() != 0;
    }

    private static Object filterTabs(Object original) throws Throwable {
        if (original == null) return null;
        List<?> tabs = list(call(original, "getTabDtoList"));
        int mask = currentTabMask();
        lastAppliedTabMask = mask;
        Object state = XposedHelpers.getAdditionalInstanceField(original, VISIBLE_TABS);
        int selected = (Integer) call(original, "getDefaultSelected");
        // Fragment, navigation and pager must share one visible structure for deep-link selection.
        if (state instanceof TabSnapshot saved && saved.mask == mask && saved.source.equals(tabs)
                && saved.selected == selected) return saved.copy;
        List<?> kept = visibleTabs(tabs);
        if (kept == tabs) return original;
        Object selectedTab = selected >= 0 && selected < tabs.size() ? tabs.get(selected) : null;
        Object copy = copyDto(original);
        call(copy, "setTabDtoList", kept);
        call(copy, "setDefaultSelected", Math.max(0, kept.indexOf(selectedTab)));
        XposedHelpers.setAdditionalInstanceField(original, VISIBLE_TABS, new TabSnapshot(mask, tabs, copy, selected));
        return copy;
    }

    private static List<Object> historyOnly(List<?> cards) throws Throwable {
        ArrayList<Object> kept = new ArrayList<>();
        if (cards == null) return kept;
        for (Object card : cards) {
            int code = (Integer) call(card, "getCode");
            // ml2 registers precisely these four search-history card renderers.
            if (code == 161 || code == 154 || code == 40117 || code == 100204) kept.add(card);
        }
        return kept;
    }

    private static boolean mineEnabled() {
        return enabled("hide_mine_recommendations") || enabled("hide_mine_booking")
                || enabled("hide_mine_welfare_quick") || enabled("hide_mine_clean");
    }

    private static List<Object> filterMine(List<?> cards) throws Throwable {
        ArrayList<Object> kept = new ArrayList<>();
        for (Object card : cards) {
            int code = (Integer) call(card, "getCode");
            if (enabled("hide_mine_clean") && (code == 40080 || code == 40087)) continue;
            if (enabled("hide_mine_welfare_quick") && (code == 40149 || code == 40156)) continue;
            // App-management, security and uninstall cards have their own non-recommendation DTOs.
            if (enabled("hide_mine_recommendations") && isRecommendation(card)) continue;
            if (instance(card, DTO + "NavCardDto") || instance(card, DTO + "BannerCardDto")) {
                List<?> banners = list(call(card, "getBanners"));
                if (banners != null) {
                    ArrayList<Object> filtered = new ArrayList<>();
                    for (Object banner : banners) {
                        if (banner == null || !hideEntry((String) call(banner, "getActionParam"))) filtered.add(banner);
                    }
                    if (filtered.size() != banners.size()) {
                        if (filtered.isEmpty()) continue;
                        card = copyDto(card);
                        call(card, "setBanners", filtered);
                    }
                }
            } else if (code == 100101 && instance(card, DTO + "ToolsCardDto") && enabled("hide_mine_clean")) {
                List<?> tools = list(call(card, "getToolItems"));
                if (tools != null) {
                    ArrayList<Object> filtered = new ArrayList<>();
                    for (Object tool : tools) if (tool == null || !"2".equals(call(tool, "getType"))) filtered.add(tool);
                    if (filtered.size() != tools.size()) {
                        if (filtered.isEmpty()) continue;
                        card = copyDto(card);
                        call(card, "setToolItems", filtered);
                    }
                }
            }
            kept.add(card);
        }
        return kept;
    }

    private static boolean hideEntry(String action) {
        if (action == null) return false;
        Uri uri = Uri.parse(action);
        if (!"oap".equals(uri.getScheme()) || !"mk".equals(uri.getHost())) return false;
        String path = uri.getPath();
        if (path == null) return false;
        if (enabled("hide_mine_booking") && (path.equals("/booked") || path.equals("/new_booked")
                || path.equals("/booked/event"))) return true;
        if (enabled("hide_mine_clean") && path.equals("/tshcln")) return true;
        // CardMainUriHandler also routes generic card pages to the Quick App feed.
        if (enabled("hide_mine_welfare_quick") && (path.equals("/cardstyle") || path.equals("/cardstyle/recmd"))) {
            String page = uri.getQueryParameter("p");
            if (page != null) {
                String target = Uri.parse(page).getPath();
                if ("/page/instant".equals(target) || "page/instant".equals(target)) return true;
            }
        }
        return enabled("hide_mine_welfare_quick") && (path.equals("/welfare")
                || path.equals("/welfare/home") || path.equals("/welfare/stimulation")
                || path.equals("/vip/welfare") || path.equals("/card/instant") || path.equals("/contentflow/instant"));
    }

    private static boolean isRecommendation(Object card) {
        for (String name : new String[]{"AppCardDto", "AppListCardDto", "ResourceListCardDto", "DailyRecommendListCardDto"}) {
            if (instance(card, DTO + name)) return true;
        }
        return false;
    }

    private static boolean instance(Object object, String type) {
        for (Class<?> c = object.getClass(); c != null; c = c.getSuperclass()) if (c.getName().equals(type)) return true;
        return false;
    }

    // Copy the exact DTO class and inherited metadata; never copy Android LayoutParams or views.
    private static Object copyDto(Object original) throws Throwable {
        Object copy = original.getClass().getDeclaredConstructor().newInstance();
        for (Class<?> c = original.getClass(); c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                field.set(copy, field.get(original));
            }
        }
        return copy;
    }

    private static Object owner(Object callback, String type) throws Throwable {
        for (Field field : callback.getClass().getDeclaredFields()) {
            if (field.getType().getName().equals(type)) { field.setAccessible(true); return field.get(callback); }
        }
        throw new NoSuchFieldException(type);
    }

    static Object call(Object target, String method, Object... args) { return XposedHelpers.callMethod(target, method, args); }
    private static List<?> list(Object value) { return value instanceof List<?> l ? l : null; }
}
