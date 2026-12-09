package com.rikumi.colorosmod.hooks;

import java.util.*;

public final class StoreSearchResultFilterTest {
    public static class ResourceDto {
        String name, shortDesc;
        Object description, aiExplainDescLabelDto, recDescription;
        public ResourceDto() {}
    }
    public static class AppCardDto {
        ResourceDto app;
        int code;
        public AppCardDto() {}
    }
    public static class AppListCardDto {
        List<ResourceDto> apps;
        public AppListCardDto() {}
    }
    public static class BannerCardDto { public BannerCardDto() {} }
    public static void main(String[] args) throws Exception {
        ResourceDto promoted = new ResourceDto();
        promoted.name = "欢律"; promoted.shortDesc = "更新优化"; promoted.aiExplainDescLabelDto = new Object();
        ResourceDto ordinary = new ResourceDto(); ordinary.name = "汽水音乐"; ordinary.shortDesc = "随时随地懂你想听";
        AppCardDto app = new AppCardDto(); app.app = promoted; app.code = 7002;
        AppCardDto normal = new AppCardDto(); normal.app = ordinary;
        AppListCardDto group = new AppListCardDto(); group.apps = List.of(promoted, ordinary);
        List<?> cached = List.of(app, normal, new BannerCardDto(), group);
        var filtered = StoreSearchResultFilter.filter(cached);
        if (filtered.size() != 3) throw new AssertionError("banner remains");
        AppCardDto clean = (AppCardDto) filtered.get(0);
        if (clean.app.name != promoted.name || clean.code != app.code) throw new AssertionError("app result changed");
        if (clean.app.aiExplainDescLabelDto != null || clean.app.shortDesc != null) throw new AssertionError("promotional caption remains");
        if (filtered.get(1) != normal || !ordinary.shortDesc.equals("随时随地懂你想听")) throw new AssertionError("ordinary description removed");
        if (promoted.aiExplainDescLabelDto == null || promoted.shortDesc == null || cached.size() != 4) throw new AssertionError("cache mutated");
        AppListCardDto cleanGroup = (AppListCardDto) filtered.get(2);
        if (cleanGroup.apps.get(0) == promoted || cleanGroup.apps.get(1) != ordinary) throw new AssertionError("group cleanup");
        if (StoreSearchResultFilter.filter(filtered).get(0) != clean) throw new AssertionError("duplicate filtering changed result");
        System.out.println("Search-result banners/captions, normal descriptions, grouped apps and cached DTO preservation passed");
    }
}
