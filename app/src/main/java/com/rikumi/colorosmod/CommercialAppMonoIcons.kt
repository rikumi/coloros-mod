package com.rikumi.colorosmod

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.SmallTitleDefaults
import io.github.suqi8.coui.kmp.theme.COUITheme

private data class MonoAppIconSpec(
    val pkg: String,
    val label: String,
    @DrawableRes val resId: Int,
)

// Monochrome icons sourced from Lawnicons (Apache-2.0).
private val COMMERCIAL_APP_ICON_SPECS = listOf(
    MonoAppIconSpec("com.tencent.mm", "WeChat", R.drawable.ic_mono_wechat),
    MonoAppIconSpec("com.tencent.mobileqq", "QQ", R.drawable.ic_mono_qq),
    MonoAppIconSpec("com.tencent.wework", "WeCom", R.drawable.ic_mono_wecom),
    MonoAppIconSpec("com.taobao.taobao", "Taobao", R.drawable.ic_mono_taobao),
    MonoAppIconSpec("com.taobao.idlefish", "Xianyu", R.drawable.ic_mono_xianyu),
    MonoAppIconSpec("com.eg.android.AlipayGphone", "Alipay", R.drawable.ic_mono_alipay),
    MonoAppIconSpec("com.netease.cloudmusic", "NetEase Cloud Music", R.drawable.ic_mono_netease),
    MonoAppIconSpec("com.xingin.xhs", "Xiaohongshu", R.drawable.ic_mono_xhs),
    MonoAppIconSpec("com.ss.android.ugc.aweme", "Douyin", R.drawable.ic_mono_douyin),
    MonoAppIconSpec("com.jingdong.app.mall", "JD", R.drawable.ic_mono_jd),
    MonoAppIconSpec("com.xunmeng.pinduoduo", "Pinduoduo", R.drawable.ic_mono_pdd),
    MonoAppIconSpec("com.sankuai.meituan", "Meituan", R.drawable.ic_mono_meituan),
)

@Composable
internal fun CommercialAppsDisclosureFooter() {
    val summaryColor = settingsSummaryTextColor()
    val prefix = stringResource(R.string.privacy_commercial_apps_prefix)
    val suffix = stringResource(R.string.privacy_commercial_apps_suffix)

    val textStyle = COUITheme.textStyles.subtitle.copy(
        color = summaryColor,
        lineHeight = 19.sp,
    )

    val annotated = buildAnnotatedString {
        append(prefix)
        COMMERCIAL_APP_ICON_SPECS.forEach { spec ->
            appendInlineContent(spec.pkg, spec.label)
        }
        append(suffix)
    }

    val inlineContent = COMMERCIAL_APP_ICON_SPECS.associate { spec ->
        spec.pkg to InlineTextContent(
            placeholder = Placeholder(
                width = 17.sp,
                height = 15.sp,
                placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(spec.resId),
                    contentDescription = spec.label,
                    tint = summaryColor,
                    modifier = Modifier.size(14.5.dp),
                )
            }
        }
    }

    BasicText(
        text = annotated,
        style = textStyle,
        inlineContent = inlineContent,
        modifier = Modifier
            .padding(SmallTitleDefaults.InsideMargin)
            .padding(bottom = 8.dp),
    )
}
