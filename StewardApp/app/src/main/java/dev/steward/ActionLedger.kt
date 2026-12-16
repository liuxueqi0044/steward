package dev.steward

import dev.steward.ui.UiItem
import dev.steward.ui.UiPage
import dev.steward.ui.UiUnavailable
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One instance per task. Only confirmed submissions survive the UI session. */
internal class ActionLedger(
    private val ledger: Ledger,
    private val options: Options,
    private val taskId: String,
    private val pkg: String,
    private val conversation: String
) {
    private companion object {
        const val UNLABELLED = "unlabelled"
        val spaces = Regex("""[\p{C}\s]+""")
        val generic = Regex("""(?i)(?:笔记|帖子|详情|笔记详情|帖子详情|发布笔记|(?:全部)?评论(?:区|[（( ]\d+[）)]?)?|回复|发送|发布|comments?|details?|共?\s*\d+\s*条评论)""")
        val postTitle = Regex("""(?i)(?:^|_)(?:note|post|article|topic)_?title(?:$|_)""")
        val secret = Regex("""(?i)(?:bearer|api[ _-]?key|token|password|密码|密钥|令牌)\s*[:：= ]\s*\S+""")
        val actions = mapOf("comment" to "评论", "publish" to "发布", "send" to "发送",
            "reply_notification" to "通知回复", "reply_ui" to "界面回复")
    }

    private data class PageTitle(val pkg: String, val display: Int, val text: String?)
    private data class Draft(val page: PageTitle, val activity: String, val text: String)
    private var lastPage: PageTitle? = null
    private var draft: Draft? = null
    private var unlabelled: ActionEntry? = null

    private fun clean(value: String): String {
        val safe = Guard.scrub(value, options).replace(spaces, " ").trim()
        return if (Guard.sensitive(safe) || secret.containsMatchIn(safe)) "[敏感信息已过滤]" else safe
    }

    suspend fun recent(): JsonArray {
        val since = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        return JsonArray(ledger.recentActions(pkg, since).map {
            val date = Instant.ofEpochMilli(it.createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
            JsonPrimitive("$date " + clean(it.summary).take(200))
        })
    }

    private fun entry(owner: String, target: String, action: String, text: String): ActionEntry {
        val title = clean(target)
        val content = clean(text)
        val description = buildString {
            append(if (title.isEmpty()) "未显示标题的页面" else "《" + title.take(80) + "》")
            append("已提交").append(actions.getValue(action))
            if (content.isNotEmpty()) append("「").append(content.take(80)).append("」")
        }
        return ActionEntry(taskId = taskId, pkg = owner, targetKey = digest("$owner|$title"),
            actionType = action, contentHash = digest(content), summary = description)
    }

    suspend fun recordReply(text: String, channel: String) {
        require(channel == "reply_notification" || channel == "reply_ui")
        submitted(entry(pkg, conversation, channel, text))
    }

    private fun UiPage.commentEditor() = activity.contains("comment", ignoreCase = true) ||
        items.values.any { it.edit && ("评论" in it.hint || "说点什么" in it.hint || it.anchor.contains("comment", true)) }

    private fun title(page: UiPage): PageTitle {
        val rows = page.items.values.filter { !it.edit && !it.scroll && !it.inList }
        fun meaningful(label: String) = label.isNotBlank() && !generic.matches(label)
        // A detail view can itself be a RecyclerView. Only trust a unique post title from a list.
        val post = page.items.values.asSequence().filter {
            !it.edit && !it.scroll && postTitle.containsMatchIn(it.anchor.substringAfterLast('/'))
        }.map { clean(it.label) }.filter(::meaningful).distinct().singleOrNull()
        val heading = post ?: rows.asSequence().filter { it.isTitle }.map { clean(it.label) }.firstOrNull(::meaningful)
        // NoteCommentActivity can expose just the editor. Keep the preceding post, never another app's title.
        val prior = lastPage?.takeIf { it.pkg == page.packageName && it.display == page.displayId }
        val fallback = if (page.commentEditor()) prior?.text else null
        val body = rows.firstOrNull { !it.button && it.label.length >= 5 && meaningful(it.label.trim()) }
        return PageTitle(page.packageName, page.displayId, heading ?: fallback ?: body?.let { clean(it.label) })
    }

    fun observed(page: UiPage) {
        val current = title(page)
        if (draft?.page != current || draft?.activity != page.activity) draft = null
        lastPage = current
    }

    fun typed(page: UiPage, text: String) {
        unlabelled = null
        draft = Draft(title(page), page.activity, clean(text))
    }

    private fun tapTarget(page: UiPage, args: JsonObject): UiItem? {
        val x = args.number("x")
        val y = args.number("y")
        // Accessibility snapshots retain centres, not hit rectangles. Do not guess between neighbours.
        return page.items.values.singleOrNull {
            it.interactive && it.enabled && abs(it.x - x) <= 48 && abs(it.y - y) <= 48
        }
    }

    /** Called before the gesture with the actual, re-resolved live control ID. No write on failure. */
    suspend fun submission(page: UiPage, name: String, args: JsonObject, resolvedId: Int? = null): ActionEntry? {
        if (name != "click_node" && name != "tap") return null
        unlabelled = null
        if (!options.accepts(page.packageName)) return null
        val button = if (name == "tap") tapTarget(page, args)
            else page.items[resolvedId ?: args.number("id")] ?: return null
        if (button != null && (!button.enabled || !button.button || button.edit || button.scroll)) return null
        val current = title(page)
        val typed = draft?.takeIf { it.page == current && it.activity == page.activity }
        val editor = page.items.values.singleOrNull { it.edit && it.enabled && !it.inList }
        val visible = editor?.label?.takeIf { it.isNotBlank() && it != editor.hint }?.let(::clean)
        val text = visible ?: typed?.text.orEmpty()
        val label = button?.let {
            it.card?.button?.label?.takeIf(String::isNotBlank) ?: it.label.ifBlank { it.description }
        }.orEmpty().trim().removeSuffix("，按钮").lowercase()
        val action = when (label) {
            "发布评论", "发表评论", "发送评论", "提交评论", "发布回复", "post comment" -> "comment"
            "评论", "comment" -> {
                if (typed == null || editor == null || button == null || button.inList ||
                    !page.commentEditor() || abs(editor.y - button.y) > 96) return null
                "comment"
            }
            "发送", "确认发送", "send" -> if (page.commentEditor()) "comment" else "send"
            "发布", "确认发布", "立即发布", "发布笔记", "publish", "post" ->
                if (page.commentEditor()) "comment" else "publish"
            "" -> UNLABELLED
            else -> return null
        }
        val target = current.text.orEmpty()
        if (text.isEmpty() && (action != "comment" || target.isEmpty())) return null
        // Without a visible title compare only identical drafts on the same page structure.
        val key = if (target.isNotEmpty()) digest(page.packageName + "|" + target)
            else digest("page|" + page.packageName + "|" + page.activity + "|" + page.anchors.sorted())
        val proposed = if (action == UNLABELLED)
            ActionEntry(taskId = taskId, pkg = page.packageName, targetKey = key,
                actionType = action, contentHash = digest(text), summary = target)
        else entry(page.packageName, target, action, text).copy(targetKey = key)
        val duplicate = ledger.actionsForTask(taskId).any {
            it.pkg == proposed.pkg && it.targetKey == proposed.targetKey &&
                (it.actionType == action || action == UNLABELLED) &&
                (it.contentHash == proposed.contentHash || action == "comment" && target.isNotEmpty())
        }
        if (duplicate) throw UiUnavailable("本任务已向同一目标提交过该操作，请核对现有结果，禁止重复提交")
        return proposed.takeIf { text.isNotEmpty() }
    }

    suspend fun submitted(action: ActionEntry) {
        if (action.actionType == UNLABELLED) {
            unlabelled = action
            return
        }
        // A cancellation between the accepted click and re-reading the page must not lose the receipt.
        withContext(NonCancellable) {
            ledger.addAction(action.copy(createdAt = System.currentTimeMillis()))
        }
        draft = null
        unlabelled = null
    }

    /** Record an owner-authorized write through an unlabelled control. This never dispatches an action. */
    suspend fun recordSubmission(action: String, target: String, content: String) {
        val pending = unlabelled ?: throw UiUnavailable("没有可补记的无文字按钮操作")
        if (action !in setOf("comment", "publish", "send") || target.isBlank() || target.length > 160 ||
            content.isBlank() || content.length > 4096 || clean(target) != target.trim() ||
            Guard.scrub(content, options) != content || Guard.sensitive(content) || secret.containsMatchIn(content) ||
            digest(clean(content)) != pending.contentHash ||
            (pending.summary.isNotBlank() && pending.summary != target.trim()))
            throw UiUnavailable("补记参数包含敏感信息或与最近的提交不一致")
        val row = entry(pending.pkg, target, action, content)
        submitted(row.copy(targetKey = pending.targetKey, summary = "模型补记 · " + row.summary))
    }
}
