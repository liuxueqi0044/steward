package dev.steward.ui

import dev.steward.Guard
import dev.steward.Park

/** Protected screens and lost permissions stop execution. Known UI issues have distinct subtypes. */
open class UiBlocked(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A person must complete the Android verification or payment page before the task can resume. */
internal class UiVerification(message: String) : UiBlocked(message)

/** The requested action was not applied. The caller may observe again and revise the plan. */
internal class UiUnavailable(message: String) : UiBlocked(message)

/** An action may have reached the app. Observe again before taking any further action. */
internal class UiUnconfirmed(message: String, cause: Throwable? = null) : UiBlocked(message, cause)

class UiPage internal constructor(
    val packageName: String,
    val activity: String,
    val displayId: Int,
    val anchors: List<String>,
    val text: String,
    internal val generation: Long,
    internal val items: Map<Int, UiItem> = emptyMap()
)

private const val CARD_LIMIT = 160
private const val SHORT_BUTTON = 12

/** Keep the unabridged fields for guard checks, exact matching and conversation titles. */
internal data class UiCard(val button: UiItem, val texts: List<UiItem>, val exactLabel: String?)

/** slot is the index of the original node, independent of the compressed short ID. */
internal data class UiItem(
    val slot: Int,
    val parent: Int?,
    val children: Int,
    val label: String,
    val hint: String,
    val anchor: String,
    val x: Int,
    val y: Int,
    val button: Boolean = false,
    val edit: Boolean = false,
    val scroll: Boolean = false,
    val heading: Boolean = false,
    val enabled: Boolean = true,
    val inList: Boolean = false,
    val nativeButton: Boolean = false,
    val description: String = "",
    val card: UiCard? = null
) {
    val interactive get() = button || edit || scroll
    val isTitle get() = heading || titleId.matches(anchor.substringAfterLast('/'))

    private fun String.quoted(limit: Int = 100) = UiSemantics.redact(take(limit + 50)).take(limit).replace(places, " ").trim()
        .replace("\\", "\\\\").replace("\"", "\\\"")

    fun render(id: Int): String = buildString {
        val kind = when {
            edit -> "edit"
            button -> "btn"
            scroll -> "list"
            isTitle -> "title"
            else -> "txt"
        }
        val limit = if (button && !edit) CARD_LIMIT else 100
        append("[#").append(id).append("] ").append(kind).append(" \"").append(label.quoted(limit)).append('"')
        if (edit && hint.isNotBlank()) append(" hint=\"").append(hint.quoted()).append('"')
        if (interactive) append(" (").append(x).append(',').append(y).append(')')
        if (!enabled) append(" disabled")
    }

    companion object {
        private val places = Regex("""[\p{C}\s]+""")
        private val titleId = Regex("""(?i)(?:.*_)?(?:title|conversation_name|chat_name|contact_name)(?:_text|_view)?""")
    }
}

internal object UiSemantics {
    // Field hints and input descriptions carry role information. Body text in a
    // conversation never goes through this broad input-only classifier.
    private val challenge = Regex(
        """(?i)验证码|校验码|动态码|人机验证|安全验证|图形验证|滑块验证|短信校验|人脸识别|人脸验证|刷脸验证|密码|付款码|支付确认|指纹验证|captcha|one[- ]time (?:code|password)|verification code|pass(word|code)|biometric|confirm payment|face id|(?:^|\W)otp(?:$|\W)"""
    )

    fun requiresUser(text: CharSequence?) = text != null && challenge.containsMatchIn(text)

    private val protectedPage = Regex(
        """(?i)(?:请|请您)?(?:输入|进行|完成|通过)?(?:手机|短信|图形|动态|登录|支付|交易|银行卡)?(?:验证码|校验码|人机验证|安全验证|滑块验证|身份验证|短信验证|指纹验证|生物识别|指纹识别|人脸识别|人脸验证|刷脸验证|密码|支付密码)(?:以继续|继续|验证)?|(?:请)?(?:确认付款|确认支付|立即支付|立即付款|支付确认|付款确认|确认转账|确认汇款|验证支付密码|刷脸支付)(?:\s*[¥￥]?\s*\d[\d,.]*元?)?|(?:enter |complete |verify )?(?:captcha|verification code|passcode|password|biometric verification|face id|fingerprint|confirm payment|pay now|one[- ]time (?:code|password))"""
    )
    private val validationActivity = Regex(
        """(?i)(?:Pay(?:ment)?Confirm|ConfirmPay|PayPassword|SmsVerif|Captcha|Biometric(?:Auth|Prompt)|FaceVerif|FingerprintAuth|OtpVerif|VerifyCode|WalletPay)(?:\w*Activity|\w*Dialog)?$"""
    )
    private val explicitPrompt = Regex(
        """(?i)^(?:请(?:您)?(?:输入|填写|进行|完成|使用|通过|验证).{0,12}(?:验证码|校验码|支付密码|指纹|生物识别|人脸|刷脸|滑块|人机验证)|(?:请)?(?:拖动|按住)滑块|(?:请)?(?:验证指纹|扫描面部)|(?:enter|verify|scan|use) (?:your )?(?:fingerprint|face id|one[- ]time code|verification code|password))"""
    )
    private val secretValue = Regex(
        """(?i)(?:验证码|校验码|动态码|密码|短信口令|verification code|one[- ]time (?:code|password)|passcode|\botp\b)\D{0,10}\d{4,10}|\d{4,10}\D{0,10}(?:验证码|校验码|动态码|verification code|one[- ]time (?:code|password)|\botp\b)|(?:密码|password|passcode)\s*[=：:是为]\s*\S{4,}"""
    )
    fun redact(value: String): String = value.replace(secretValue, "[验证信息已隐藏]")

    private fun protectedTitle(label: String) = protectedPage.matches(label.trim().trimEnd('。', '!', '！', ':', '：')) ||
        explicitPrompt.containsMatchIn(label.trimStart())

    private val payAction = Regex(
        """(?i)^(?:请)?(?:确认付款|确认支付|立即付款|立即支付|支付确认|付款确认|确认转账|确认汇款|刷脸支付|confirm payment|pay now)(?:\s*[¥￥]?\s*\d[\d,.]*元?)?[。!！]?$"""
    )
    private val paymentField = Regex("""^(?:收款方|收款人|收款商户|付款方式|支付方式|订单金额|应付金额|付款金额)(?:\s*[:：].*)?$""")
    private val amountPrefix = Regex("""^(?:[¥￥]|(?:转账|付款|支付|汇款|打款|金额)\s*[:：]?)$""")
    private val paymentCue = Regex(
        """(?i)收款方|收款人|收款商户|付款方式|支付方式|订单金额|应付金额|付款金额|确认付款|确认支付|立即付款|立即支付|确认转账|确认汇款|提交订单|去结算|立即购买|刷脸支付|confirm payment|pay now|checkout|place order"""
    )

    fun isPaymentContext(rows: List<UiItem>, windowTitle: String = ""): Boolean {
        if (paymentCue.containsMatchIn(windowTitle)) return true
        return rows.any { row ->
            paymentField.matches(row.label.trim()) ||
                ((row.button || row.nativeButton || row.isTitle) &&
                    (paymentCue.containsMatchIn(row.label) || paymentCue.containsMatchIn(row.description)))
        }
    }

    /** Evaluate the original visible fields before abbreviation, folding and the model's size budget. */
    fun checkLimit(rows: List<UiItem>, limit: Double?, windowTitle: String = "") {
        if (limit == null) return
        fun enforce(value: String) {
            if (value.isNotEmpty() && Guard.aboveLimit(value, limit)) {
                throw Park("LIMIT", "当前页面金额超出设定阈值")
            }
        }
        enforce(windowTitle)
        var previous: UiItem? = null
        for (row in rows) {
            enforce(row.label)
            enforce(row.hint)
            if (row.description != row.label) enforce(row.description)
            val prior = previous
            if (prior != null && prior.parent == row.parent && amountPrefix.matches(prior.label.trim())) {
                enforce(prior.label + " " + row.label)
            }
            previous = row
        }
    }

    fun checkPage(rows: List<UiItem>, activity: String, title: String, top: Int, height: Int, dialog: Boolean) {
        val fields = sourceRows(rows)
        val controls = fields.filterNot { it.inList || it.scroll }
        val hasComposer = controls.any { it.edit && it.y - top >= height / 2 }
        val chat = hasComposer && (controls.any { it.isSend() } || activity.contains("chat", true))
        val checkout = fields.any { paymentField.matches(it.label.trim()) }
        // A RecyclerView can render a checkout button or a clickable message bubble.
        // A list alone is neither a reason to trust the control nor to block a chat.
        val payment = rows.any { row ->
            if (!row.button && !row.nativeButton) return@any false
            fun paymentAction(field: UiItem): Boolean {
                val label = field.label.trim()
                val description = field.description.trim()
                val explicit = payAction.matches(label) || payAction.matches(description)
                val generic = label in setOf("付款", "支付", "确认", "转账") && checkout
                return (explicit || generic) && (!row.inList || dialog || !chat || row.nativeButton || checkout ||
                    Guard.aboveLimit(label, 0.0) || Guard.aboveLimit(description, 0.0))
            }
            paymentAction(row.card?.button ?: row) || row.card?.texts?.any(::paymentAction) == true
        }
        if (payment) throw UiVerification("当前页面含支付确认操作，需要机主本人完成")
        if (validationActivity.containsMatchIn(activity.substringAfterLast('.')) ||
            protectedTitle(title) && (dialog || !hasComposer) ||
            controls.any { row ->
                val header = row.isTitle || (row.y - top in 0..height / 7 && !hasComposer)
                row.edit && requiresUser(row.hint) ||
                    protectedTitle(row.label) && (row.button || header || dialog ||
                        !hasComposer && row.label.trim() !in setOf("密码", "验证码", "校验码", "指纹验证"))
            }
        ) throw UiVerification("验证或支付确认界面需要机主本人操作")
    }

    /**
     * Give each visible branch a turn before exhausting a long history list.
     * Visit both ends of a wide container, so a composer after thousands of
     * messages is still found. The budget includes null and invisible children.
     */
    internal fun <T : Any> walk(
        root: T, count: (T) -> Int, child: (T, Int) -> T?, budget: Int = 3000,
        visit: (T, Int, Int?) -> Boolean
    ): Boolean {
        class Branch(val node: T, val slot: Int, val depth: Int, val size: Int, var cursor: Int = 0)
        val pending = ArrayDeque<Branch>()
        var inspected = 1
        var cut = false
        fun inspect(item: T, parent: Int?, depth: Int) {
            if (!visit(item, inspected, parent)) return
            val n = count(item)
            if (n <= 0) return
            if (depth >= 80) cut = true else pending.addLast(Branch(item, inspected, depth, n))
        }
        inspect(root, null, 0)
        while (pending.isNotEmpty() && inspected < budget) {
            val branch = pending.removeFirst()
            repeat(minOf(8, budget - inspected, branch.size - branch.cursor)) {
                val k = branch.cursor++
                val index = when {
                    branch.size <= 32 -> k
                    k % 2 == 0 -> k / 2
                    else -> branch.size - 1 - k / 2
                }
                inspected++
                child(branch.node, index)?.let { inspect(it, branch.slot, branch.depth + 1) }
            }
            if (branch.cursor < branch.size) pending.addLast(branch)
        }
        return cut || pending.isNotEmpty()
    }

    /** The walk visits parents before children, but it may interleave several cards. */
    fun flatten(items: List<UiItem>): List<UiItem> {
        val visible = items.associateByTo(linkedMapOf()) { it.slot }
        for (item in items.asReversed()) {
            val child = visible[item.slot] ?: continue
            val parent = visible[child.parent] ?: continue
            if (parent.children != 1 || parent.edit || child.edit || parent.scroll || child.inList != parent.inList) continue
            if (parent.label.isNotBlank() && parent.label != child.label) continue
            if (!child.interactive && !child.nativeButton && !child.isTitle) {
                if (parent.button && child.label.length > CARD_LIMIT) continue
                // A layout wrapper may span a whole card. Its centre is a poor
                // reading-order key for a small label in one corner of it.
                visible[parent.slot] = if (parent.interactive || parent.isTitle) parent.copy(label = child.label)
                    else parent.copy(label = child.label, x = child.x, y = child.y)
                visible.remove(child.slot)
            } else if (!parent.interactive && !parent.isTitle) {
                visible.remove(parent.slot)
            }
        }

        // Only a plain wrapper can pass its owner on. A nested control, even a
        // disabled one, starts a new subtree and never donates text to its parent.
        val owners = hashMapOf<Int, UiItem>()
        val groups = linkedMapOf<Int, MutableList<UiItem>>()
        for (node in items) {
            if (node.interactive || node.nativeButton) {
                if (node.button && !node.edit && !node.scroll && visible.getValue(node.slot).label.trim().length <= SHORT_BUTTON) {
                    owners[node.slot] = node
                }
                continue
            }
            val owner = owners[node.parent] ?: continue
            if (node.inList != owner.inList) continue
            owners[node.slot] = owner
            val text = visible[node.slot] ?: continue
            if (text.label.isNotBlank()) groups.getOrPut(owner.slot) { mutableListOf() } += text
        }
        for ((slot, texts) in groups) {
            val button = visible.getValue(slot)
            val label = StringBuilder(button.label.trim())
            val seen = hashSetOf(label.toString())
            val covered = mutableListOf<UiItem>()
            var preview = false
            texts.sortWith(compareBy<UiItem> { it.y }.thenBy { it.x }.thenBy { it.slot })
            for (text in texts) {
                val part = text.label.trim()
                if (part !in seen) {
                    val separator = if (label.isEmpty()) "" else " · "
                    val room = CARD_LIMIT - label.length - separator.length
                    if (part.length > room) {
                        // Preview a long first field, but leave its full row addressable.
                        if (seen.size == 1 && room > 1) {
                            val prefix = redact(part.take(room + 50)).take(room - 1).dropLastWhile { it.isHighSurrogate() }
                            label.append(separator).append(prefix).append('…')
                            preview = true
                        }
                        break
                    }
                    label.append(separator).append(part)
                    seen += part
                }
                covered += text
                visible.remove(text.slot)
            }
            val summary = label.toString()
            visible[slot] = button.copy(label = summary, card = UiCard(button, covered, summary.takeUnless { preview }))
        }
        return visible.values.filter { it.interactive || it.label.isNotBlank() }
    }

    /** Navigation uses the original button text. Keep card aliases for exact skill lookup. */
    fun semanticRows(rows: List<UiItem>): List<UiItem> = rows.map { row ->
        row.card?.let { it.button.copy(card = it) } ?: row
    }

    private fun sourceRows(rows: List<UiItem>): List<UiItem> {
        if (rows.none { it.card != null }) return rows
        return buildList {
            for (row in rows) {
                val card = row.card
                if (card == null) add(row) else {
                    add(card.button)
                    addAll(card.texts)
                }
            }
        }
    }

    /** Keep important controls even when an app exposes hundreds of history rows. */
    fun select(items: List<UiItem>, maxChars: Int = 1750, maxItems: Int = 64): List<UiItem> {
        var remaining = maxChars
        val selected = hashSetOf<Int>()
        val priority = items.sortedBy {
            when {
                it.edit || it.isTitle || it.isSend() -> 0
                it.button || it.scroll -> 1
                else -> 2
            }
        }
        for (item in priority) {
            if (selected.size >= maxItems) break
            val cost = item.render(maxItems).length + 1
            if (remaining >= cost) {
                selected += item.slot
                remaining -= cost
            }
        }
        return items.filter { it.slot in selected }
    }

    internal fun structurallySame(old: UiPage, live: UiPage): Boolean =
        old.packageName == live.packageName && old.displayId == live.displayId &&
            old.activity == live.activity && old.anchors == live.anchors

    private fun sameControl(a: UiItem, b: UiItem): Boolean =
        a.button == b.button && a.edit == b.edit && a.scroll == b.scroll &&
            a.anchor == b.anchor &&
            (a.label == b.label || (a.edit && a.hint.isNotBlank() && a.hint == b.hint)) &&
            kotlin.math.abs(a.x - b.x) <= 48 && kotlin.math.abs(a.y - b.y) <= 48

    /** Tolerate live timestamps or banners ticking elsewhere on screen if the target control itself did not change. */
    internal fun resolveStableTarget(old: UiPage, live: UiPage, id: Int): Int? {
        if (old.packageName != live.packageName || old.displayId != live.displayId || old.activity != live.activity) {
            return null
        }
        val wanted = old.items[id] ?: return null
        val direct = live.items[id]
        if (direct != null && sameControl(wanted, direct)) return id
        return live.items.entries.singleOrNull { (_, item) -> sameControl(wanted, item) }?.key
    }

    private fun UiItem.isSend(): Boolean {
        val action = (card?.button?.label ?: label).trim()
        return button && (action == "发送" || action.equals("send", ignoreCase = true))
    }

    /** A summary is an alias only if complete. A body value can cause ambiguity,
     * but cannot by itself turn an incidental price or status into a click target. */
    private fun exactMatch(rows: List<UiItem>, label: String): UiItem? {
        if (label.isBlank()) return null
        val item = rows.singleOrNull { row ->
            val card = row.card
            row.hint == label || (card?.button?.label ?: row.label) == label || card?.exactLabel == label ||
                card?.texts?.any { it.label == label || it.hint == label } == true
        } ?: return null
        val card = item.card ?: return item
        if (card.button.label == label || item.hint == label || card.exactLabel == label) return item
        val title = card.texts.singleOrNull { it.isTitle } ?: card.texts.firstOrNull { it.label != card.button.label }
        return item.takeIf { title?.label == label }
    }

    fun uniqueButton(rows: List<UiItem>, ids: Map<Int, UiItem>, label: String): Boolean {
        val item = exactMatch(rows, label) ?: return false
        return item.button && item.enabled && (item.hint != label || item.label == label) &&
            ids.values.any { it.slot == item.slot }
    }

    fun resolve(rows: List<UiItem>, ids: Map<Int, UiItem>, label: String, id: Int?): Int {
        if (label.isBlank()) throw UiUnavailable("未指定控件文字")
        val item = exactMatch(rows, label)
            ?: throw UiUnavailable("当前页面没有唯一匹配的控件")
        val found = ids.entries.singleOrNull { it.value.slot == item.slot }?.key
            ?: throw UiUnavailable("目标控件未在本页编号")
        if (id != null && found != id) throw UiUnavailable("控件编号与文字不一致")
        return found
    }

    /** Prefer semantic headers. Fall back to the non-scrolling top bar for obfuscated IDs. */
    fun editor(rows: List<UiItem>, conversation: String, draft: String, top: Int, height: Int,
               overwriteDraft: Boolean = false): UiItem {
        val header = sourceRows(rows).filter {
            !it.edit && !it.scroll && !it.inList && it.y - top in 0..height / 5 && it.label.isNotBlank()
        }
        val titles = header.filter { it.isTitle }
        val name = conversation.trim()
        val matched = if (titles.isNotEmpty()) titles.singleOrNull()?.label?.trim() == name
            else header.singleOrNull { it.y - top in 0..height / 8 && it.label.trim() == name } != null
        if (name.isEmpty() || !matched) {
            throw UiBlocked("无法唯一核对当前会话标题")
        }
        val editor = rows.singleOrNull { it.edit && it.enabled && !it.inList && it.y >= top + height / 2 }
            ?: throw UiBlocked("找不到唯一的消息输入框")
        if (editor.label != draft) {
            if (draft.isNotEmpty()) throw UiBlocked("输入结果无法核对")
            if (!overwriteDraft) throw UiUnavailable("输入框已有草稿，未获覆盖授权，请保留原文")
        }
        return editor
    }

    fun sendButton(rows: List<UiItem>, editor: UiItem, height: Int): UiItem =
        rows.singleOrNull { it.isSend() && it.enabled && !it.inList && kotlin.math.abs(it.y - editor.y) <= height / 8 }
            ?: throw UiBlocked("无法唯一核对发送按钮")
}
