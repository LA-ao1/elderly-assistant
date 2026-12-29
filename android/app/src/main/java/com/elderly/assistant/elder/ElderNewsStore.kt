package com.elderly.assistant.elder

import android.content.Context
import com.elderly.assistant.core.network.NewsItemDto
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Local offline news cache + built-in elderly fallback news set (spec §3.8, ticket 021).
 * Guarantees offline mode never displays an empty screen.
 */
class ElderNewsStore(
    private val keyValueStore: KeyValueStore,
) {
    constructor(context: Context) : this(
        SharedPreferencesKeyValueStore(context, PREFS_NAME),
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun saveCachedNews(items: List<NewsItemDto>) {
        if (items.isEmpty()) return
        val encoded = runCatching { json.encodeToString(items) }.getOrNull() ?: return
        keyValueStore.putString(KEY_NEWS_CACHE, encoded)
    }

    fun loadCachedOrFallback(category: String? = null): List<NewsItemDto> {
        val raw = keyValueStore.getString(KEY_NEWS_CACHE)
        val cached = raw?.let {
            runCatching { json.decodeFromString<List<NewsItemDto>>(it) }.getOrNull()
        }?.takeIf { it.isNotEmpty() } ?: defaultFallbackNews

        return if (category.isNullOrBlank() || category == CATEGORY_ALL) {
            cached
        } else {
            cached.filter { it.category == category }
        }
    }

    companion object {
        private const val PREFS_NAME = "elder_news_offline_cache"
        private const val KEY_NEWS_CACHE = "cached_news_items"
        const val CATEGORY_ALL = "全部"
        val CATEGORIES = listOf(CATEGORY_ALL, "民生", "防骗", "养生")

        fun splitParagraphs(content: String): List<String> {
            val byNewline = content
                .replace("\r\n", "\n")
                .split("\n")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (byNewline.size > 1) return byNewline

            // If single block, split into manageable spoken sentences for highlighting.
            val single = byNewline.firstOrNull().orEmpty()
            if (single.isEmpty()) return emptyList()
            return single.split(Regex("(?<=[。！？])"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }

        val defaultFallbackNews: List<NewsItemDto> = listOf(
            NewsItemDto(
                id = "offline_news_1",
                title = "防骗提醒：陌生来电说“安全账户”千万别信",
                category = "防骗",
                summary = "公安机关和法院绝不会通过电话让您转账或开启屏幕共享。",
                content = "近期针对老年朋友的电信诈骗中，冒充公检法和冒充客服最为常见。\n" +
                    "第一，凡是陌生电话自称公检法，要求把钱转入所谓“安全账户”核查资金的，百分之百是诈骗。\n" +
                    "第二，凡是让您下载陌生会议软件并打开“屏幕共享”的，请立即挂断电话，不要透露任何短信验证码。\n" +
                    "第三，遇到拿不准的事情，先点桌面上的“一键呼叫儿女”，和家人核实后再操作。",
                publishedAt = 1_760_000_000_000L,
            ),
            NewsItemDto(
                id = "offline_news_2",
                title = "秋季早晚温差大，老年人晨练记住这三点",
                category = "养生",
                summary = "太阳出来再出门、穿衣注意保暖、运动前先喝半杯温水。",
                content = "季节交替时早晚气温变化明显，老年朋友晨练要讲究科学。\n" +
                    "首先，不必天没亮就出门，最好等太阳出来、气温回升后再活动，减少冷空气对心血管的刺激。\n" +
                    "其次，出门前喝半杯温开水，既能补充夜间流失的水分，也有助于平稳血压。\n" +
                    "最后，散步和太极拳是最稳妥的锻炼方式，微微出汗即可，切忌剧烈运动。",
                publishedAt = 1_759_900_000_000L,
            ),
            NewsItemDto(
                id = "offline_news_3",
                title = "社区助老服务升级：水电燃气费可由子女远程代缴",
                category = "民生",
                summary = "老人无需记复杂密码，填好户号和金额发给儿女即可轻松代缴。",
                content = "为了让老年朋友少跑腿、更安心，现在家里缴电费、水费、燃气费越来越方便。\n" +
                    "长辈只需在助手里点开“生活缴费”，选好缴费类型，填上户号和金额，点一下发给儿女。\n" +
                    "儿女手机很快就能收到通知，核对无误后帮您缴清，助手还会自动大声告诉您已经缴好啦。",
                publishedAt = 1_759_800_000_000L,
            ),
        )
    }
}
