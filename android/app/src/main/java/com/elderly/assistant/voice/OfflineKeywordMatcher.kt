package com.elderly.assistant.voice

/**
 * Built-in offline teaching script descriptor shared by voice fallback & elder home grid.
 */
data class BuiltInVoiceScript(
    val scriptId: String,
    val title: String,
    val subtitle: String,
    val keywords: List<String>,
)

/**
 * Offline keyword dictionary matcher (spec §3.3.1, ticket 012).
 * Always evaluated before network calls so core tasks remain 100% available offline.
 */
object OfflineKeywordMatcher {

    const val SCRIPT_RED_PACKET = "wx_red_packet"
    const val SCRIPT_SCAN = "wx_scan"
    const val SCRIPT_VIDEO_CALL = "wx_video_call"
    const val SCRIPT_HOSPITAL_REGISTER = "hospital_register"

    val builtInScripts: List<BuiltInVoiceScript> = listOf(
        BuiltInVoiceScript(
            scriptId = SCRIPT_RED_PACKET,
            title = "微信发红包",
            subtitle = "一步步教您发红包",
            keywords = listOf(
                "发红包", "微信红包", "红包", "转钱", "转账",
                "塞钱", "给孙子发钱", "给孩子发钱", "发个包", "微信发钱",
            ),
        ),
        BuiltInVoiceScript(
            scriptId = SCRIPT_SCAN,
            title = "微信扫一扫",
            subtitle = "扫码付钱看二维码",
            keywords = listOf(
                "扫一扫", "扫二维码", "付钱扫码", "扫码", "二维码", "扫描",
            ),
        ),
        BuiltInVoiceScript(
            scriptId = SCRIPT_VIDEO_CALL,
            title = "微信视频通话",
            subtitle = "面对面看儿女孙子",
            keywords = listOf(
                "视频通话", "打视频", "微信视频", "视频聊天", "开视频",
                "看孙子", "看闺女", "看儿子", "看女儿", "面对面", "视频",
            ),
        ),
        BuiltInVoiceScript(
            scriptId = SCRIPT_HOSPITAL_REGISTER,
            title = "手机挂号",
            subtitle = "看病预约找医生",
            keywords = listOf(
                "预约挂号", "手机挂号", "医院挂号", "挂号", "看病",
                "约医生", "找医生", "去医院", "看医生", "约号",
            ),
        ),
    )

    val availableScriptIds: List<String> = builtInScripts.map { it.scriptId }

    private val punctuationRegex = Regex("[\\s,，。！？!?、；;：:\"'（）()《》【】\\[\\]\\-]")

    /**
     * Returns the best-matching built-in script ID, or null if no offline keyword matched.
     * Scores longer/more specific keyword hits higher to resolve ambiguities deterministically.
     */
    fun match(utterance: String): String? {
        val normalized = normalize(utterance)
        if (normalized.isEmpty()) return null

        var bestScriptId: String? = null
        var bestScore = 0

        for (script in builtInScripts) {
            var score = 0
            for (keyword in script.keywords) {
                val normKeyword = normalize(keyword)
                if (normKeyword.isNotEmpty() && normalized.contains(normKeyword)) {
                    // Weight by keyword length so specific phrases ("微信视频") beat short words ("微信").
                    score += normKeyword.length * 10
                }
            }
            if (score > bestScore) {
                bestScore = score
                bestScriptId = script.scriptId
            }
        }
        return bestScriptId
    }

    internal fun normalize(raw: String): String =
        punctuationRegex.replace(raw.trim().lowercase(), "")
}
