package com.rikumi.colorosmod.hooks;

import java.util.*;

public final class StoreSearchResultFilterTest {
    public static class ResourceDto {
        String name, shortDesc;
        Object description, aiExplainDescLabelDto, recDescription;
        public ResourceDto() {}
    }
    public static class CardDto {
        int code;
        Map<String, Object> ext;
        public CardDto() {}
    }
    public static class AppCardDto extends CardDto {
        ResourceDto app;
        String contextPath, detailBackRecommendPath;
        public AppCardDto() {}
    }
    public static class AppListCardDto extends CardDto {
        List<ResourceDto> apps;
        String appContextPath, detailBackRecommendPath;
        public AppListCardDto() {}
    }
    public static class BannerCardDto { public BannerCardDto() {} }
    public static void main(String[] args) throws Exception {
        ResourceDto promoted = new ResourceDto();
        promoted.name = "欢律"; promoted.shortDesc = "更新优化"; promoted.aiExplainDescLabelDto = new Object();
        ResourceDto ordinary = new ResourceDto(); ordinary.name = "汽水音乐"; ordinary.shortDesc = "随时随地懂你想听";

        AppCardDto app = new AppCardDto(); app.app = promoted; app.code = 7002;
        app.contextPath = "/card/down/rec";
        app.detailBackRecommendPath = "/card/back/rec";
        app.ext = new HashMap<>(Map.of(
                "key_download_recommend_url", "/card/down/rec",
                "c_download_need_recommend", 1,
                "key_show_download_recommend_app_id", 12345L,
                "keep_me", "yes"));

        AppCardDto normal = new AppCardDto(); normal.app = ordinary;
        AppListCardDto group = new AppListCardDto(); group.apps = List.of(promoted, ordinary);
        group.appContextPath = "/card/list/down/rec";
        group.detailBackRecommendPath = "/card/list/back/rec";

        AppListCardDto relatedRec = new AppListCardDto();
        relatedRec.apps = List.of(ordinary);
        relatedRec.ext = Map.of("c_related", 1);

        AppListCardDto childRec = new AppListCardDto();
        childRec.apps = List.of(ordinary);
        childRec.ext = Map.of("key_is_recommend_child_card", Boolean.TRUE);

        AppListCardDto tabletDownRec = new AppListCardDto();
        tabletDownRec.code = 7064;
        tabletDownRec.apps = List.of(ordinary);

        AppListCardDto scrollDownRec = new AppListCardDto();
        scrollDownRec.code = 182;
        scrollDownRec.apps = List.of(ordinary);

        List<?> cached = List.of(app, normal, new BannerCardDto(), group, relatedRec, childRec, tabletDownRec, scrollDownRec);
        var filtered = StoreSearchResultFilter.filter(cached);
        if (filtered.size() != 3) throw new AssertionError("banner or download-recommend cards remain: " + filtered.size());

        AppCardDto clean = (AppCardDto) filtered.get(0);
        if (clean.app.name != promoted.name || clean.code != app.code) throw new AssertionError("app result changed");
        if (clean.app.aiExplainDescLabelDto != null || clean.app.shortDesc != null) throw new AssertionError("promotional caption remains");
        if (clean.contextPath != null || clean.detailBackRecommendPath != null) throw new AssertionError("context rec path remains on card");
        if (clean.ext.containsKey("key_download_recommend_url")
                || clean.ext.containsKey("c_download_need_recommend")
                || clean.ext.containsKey("key_show_download_recommend_app_id")
                || !"yes".equals(clean.ext.get("keep_me"))) {
            throw new AssertionError("card ext cleanup failed: " + clean.ext);
        }
        if (app.contextPath == null || !app.ext.containsKey("key_download_recommend_url")) {
            throw new AssertionError("original cached card mutated");
        }

        if (filtered.get(1) != normal || !ordinary.shortDesc.equals("随时随地懂你想听")) throw new AssertionError("ordinary description removed");
        if (promoted.aiExplainDescLabelDto == null || promoted.shortDesc == null || cached.size() != 8) throw new AssertionError("cache mutated");

        AppListCardDto cleanGroup = (AppListCardDto) filtered.get(2);
        if (cleanGroup.apps.get(0) == promoted || cleanGroup.apps.get(1) != ordinary) throw new AssertionError("group cleanup");
        if (cleanGroup.appContextPath != null || cleanGroup.detailBackRecommendPath != null) throw new AssertionError("group context rec path remains");
        if (group.appContextPath == null || group.detailBackRecommendPath == null) throw new AssertionError("original group mutated");

        if (StoreSearchResultFilter.filter(filtered).get(0) != clean) throw new AssertionError("duplicate filtering changed result");
        System.out.println("Search-result banners/captions, post-install recommend stripping, dynamic rec filtering, and cached DTO preservation passed");
    }
}
