package dev.steward

import java.security.MessageDigest

data class Options(
    val packages: Set<String> = emptySet(),
    val blocked: Set<String> = setOf("com.hihonor.hiboard"),
    val auto: Boolean = false, val ui: Boolean = false,
    val apiKey: String = "", val model: String = DEFAULT_MODEL,
    val phoneIp: String = "", val pcIp: String = "", val token: String = "",
    val limit: Double? = null,
    val overwriteDraft: Boolean = false,
    val treeUri: String = "",
    val reasoningEffort: String = DEFAULT_REASONING_EFFORT,
    val workscreenOnly: Boolean = false,
    val autoStartWorkDisplay: Boolean = false,
    val dailyTokenBudget: Long? = null,
    val dailyCallLimit: Int = DEFAULT_DAILY_CALL_LIMIT
) {
    fun accepts(pkg: String) = pkg in packages && pkg !in blocked && selectable(pkg)
    fun validate() {
        require(packages.all { it.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) }) { "请填写完整应用包名" }
        require(limit == null || limit.isFinite() && limit > 0) { "金额阈值须为正数" }
        require(dailyTokenBudget == null || dailyTokenBudget > 0) { "每日 Token 上限须为正整数或留空" }
        require(dailyCallLimit > 0) { "每日 API 调用上限须为正整数" }
        require(model.matches(Regex("[a-zA-Z0-9._-]{1,64}"))) { "模型名格式错误" }
        require(reasoningEffort in REASONING_EFFORTS) { "思考强度仅支持 max、high 或 low" }
        require(apiKey.all { it.code in 33..126 }) { "API Key 格式错误" }
        if (phoneIp.isNotBlank() || pcIp.isNotBlank()) {
            require(privateIp(phoneIp) && privateIp(pcIp)) { "请填写私有局域网或 Tailscale IPv4，或两端均用 127.0.0.1 联调" }
            require((phoneIp == "127.0.0.1") == (pcIp == "127.0.0.1")) { "请保持两端网络模式一致" }
            require(token.length in 32..256 && token.all { it.code in 33..126 }) { "桥接令牌需 32 至 256 位可见 ASCII 字符" }
        }
    }

    companion object {
        const val DEFAULT_MODEL = "deepseek-flash"
        const val DEFAULT_DAILY_CALL_LIMIT = 300
        const val DEFAULT_REASONING_EFFORT = "max"
        val REASONING_EFFORTS = listOf(DEFAULT_REASONING_EFFORT, "high", "low")
        private val forbiddenPackages = setOf("dev.steward", "com.android.systemui", "com.android.settings",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller", "android",
            "com.google.android.apps.bard", "com.openai.chatgpt", "com.anthropic.claude", "com.deepseek.chat")
        private val agentNames = setOf("codex", "antigravity", "gemini", "claude", "chatgpt")
        fun selectable(pkg: String) = pkg !in forbiddenPackages &&
            pkg.lowercase().split('.').none { it in agentNames }

        fun privateIp(ip: String): Boolean {
            if (ip == "127.0.0.1") return true
            if (ip.length !in 7..15) return false
            val octets = ip.split('.').map { it.toIntOrNull() ?: return false }
            if (octets.size != 4 || octets.joinToString(".") != ip || octets.any { it !in 0..255 }) return false
            return when (octets[0]) {
                10 -> true
                172 -> octets[1] in 16..31
                192 -> octets[1] == 168
                100 -> octets[1] in 64..127
                else -> false
            }
        }
    }
}

object Guard {
    private val secret = Regex("验证码|动态码|动态密码|口令|登录密码|生物识别|人脸验证|指纹验证|一次性密码|\\b(otp|passcode|verification code|one[- ]time code)\\b", RegexOption.IGNORE_CASE)
    private val money = Regex("(?:[¥￥]|转账|付款|支付|汇款|打款|金额)\\s*[:：]?\\s*([0-9,]+(?:\\.[0-9]+)?)|([0-9,]+(?:\\.[0-9]+)?)\\s*(?:元|块|人民币)")
    // Discussions about authentication are ordinary text. Remove the value, not the whole report.
    private const val CODE_LABEL = """(?:验证码|校验码|动态码|动态密码|一次性密码|短信口令|人脸验证|指纹验证|\botp\b|verification code|one[- ]time (?:code|password)|passcode)"""
    private const val CODE_VALUE = """(?=[A-Za-z0-9]{4,10}(?![A-Za-z0-9]))(?=[A-Za-z0-9]{0,9}\d)[A-Za-z0-9]{4,10}"""
    private val credential = Regex(
        """(?i)$CODE_LABEL\s*(?:是|为|is)?\s*[:：=]?\s*$CODE_VALUE|(?<![A-Za-z0-9])$CODE_VALUE\s*(?:是|为|is)?\s*(?:您的?|你的?|your )?$CODE_LABEL""" +
            """|(?:登录密码|密码|口令|password|api[_ -]?key|token)\s*(?:(?:是|为|is)?\s*[:：=]\s*|(?:是|为|is)\s*(?=[!-~]))[^\s,，。；;]+|\bsk-[A-Za-z0-9_-]{20,}"""
    )
    private val inlineImage = Regex("""(?i)data:image/[a-z0-9.+-]+;base64,[a-z0-9+/=_-]*+|[A-Za-z0-9+/]{512,}+=*""")
    fun scrub(value: String, options: Options): String {
        val clean = listOf(options.apiKey, options.token).filter { it.isNotEmpty() }
            .fold(value) { text, key -> text.replace(key, "[密钥已过滤]") }
        return inlineImage.replace(credential.replace(clean, "[验证信息已过滤]"), "[图像数据已省略]")
    }
    fun sensitive(text: String) = secret.containsMatchIn(text)
    fun aboveLimit(text: String, limit: Double?) = limit != null && money.findAll(text).any {
        (it.groupValues[1] + it.groupValues[2]).replace(",", "").toDoubleOrNull()?.let { amount -> amount > limit } == true
    }
}

fun digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    .joinToString("") { "%02x".format(it) }

class Park(val reason: String, val hint: String) : Exception(hint)
