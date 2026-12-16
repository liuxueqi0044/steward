package dev.steward

import androidx.room.Room
import dev.steward.ui.UiItem
import dev.steward.ui.UiPage
import dev.steward.ui.UiUnavailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ActionLedgerTest {
    private val pkg = "com.example.notes"
    private val second = "com.example.other"
    private val options = Options(packages = setOf(pkg, second), apiKey = "sk-example-in-tests", token = "private-pairing-value")
    private lateinit var database: StewardDb
    private lateinit var dao: Ledger
    private val click = buildJsonObject { put("id", 3) }
    private val tap = buildJsonObject { put("x", 890); put("y", 1808) }
    private fun book(id: String = "task", owner: String = pkg, conversation: String = "群聊甲") =
        ActionLedger(dao, options, id, owner, conversation)

    @Before fun open() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), StewardDb::class.java).build()
        dao = database.ledger()
    }

    @After fun close() = database.close()

    private fun page(heading: String, button: String = "发送", value: String = "",
                     owner: String = pkg, activity: String = "NoteCommentActivity",
                     hint: String = "说点什么", buttonY: Int = 1800): UiPage {
        val rows = mapOf(
            1 to UiItem(1, null, 0, heading, "", "id/title", 100, 70, heading = true),
            2 to UiItem(2, null, 0, value, hint, "id/editor", 350, 1800, edit = true),
            3 to UiItem(3, null, 0, button, "", "id/action", 900, buttonY, button = true),
            4 to UiItem(4, null, 0, "评论", "", "id/tab", 150, 110, button = true)
        )
        return UiPage(owner, activity, 8, listOf("id/title", "id/action"), "[Page] $heading", 1, rows)
    }

    private suspend fun rejected(block: suspend () -> Unit) {
        val failure = runCatching { block() }.exceptionOrNull()
        assertTrue(failure.toString(), failure is UiUnavailable)
    }

    @Test fun twoNotesHaveDistinctTargetsAndReopeningTheFirstAfterCompactionDoesNotResend() =
        runBlocking(Dispatchers.IO) {
            val ledger = book()
            val editor = page("评论")
            val first = page("第一篇笔记", activity = "NoteDetailActivity", hint = "")
            val secondNote = page("第二篇笔记", activity = "NoteDetailActivity", hint = "")
            ledger.observed(first)
            ledger.observed(editor)
            ledger.typed(editor, "同一条短评")
            val action = checkNotNull(ledger.submission(editor, "click_node", click))
            // A failed gesture never reaches submitted(), so it must not consume the target.
            assertTrue(dao.actionsForTask("task").isEmpty())
            ledger.submitted(checkNotNull(ledger.submission(editor, "tap", tap)))
            ledger.observed(secondNote)
            ledger.observed(editor)
            ledger.typed(editor, "同一条短评")
            ledger.submitted(checkNotNull(ledger.submission(editor, "click_node", click)))
            val rows = dao.actionsForTask("task")
            assertEquals(2, rows.size)
            assertEquals(action.targetKey, rows[0].targetKey)
            assertNotEquals(rows[0].targetKey, rows[1].targetKey)
            assertEquals(rows[0].contentHash, rows[1].contentHash)
            assertTrue(rows.all { it.actionType == "comment" })
            val resumed = book()
            resumed.observed(first)
            resumed.observed(editor)
            rejected { resumed.submission(editor, "click_node", click) }
            resumed.typed(editor, "改写后的重复评论")
            rejected { resumed.submission(editor, "click_node", click) }
            val next = book("next").recent().toString()
            assertTrue("第一篇笔记" in next && "第二篇笔记" in next && "同一条短评" in next)
        }

    @Test fun aUniqueArticleTitleInAListOutranksTheSharedApplicationHeader() = runBlocking(Dispatchers.IO) {
        val ledger = book()
        val original = page("笔记详情", value = "已读")
        for (title in listOf("第一篇", "第二篇")) {
            val item = UiItem(9, null, 0, title, "", "app:id/note_title", 400, 160, inList = true)
            val note = UiPage(pkg, original.activity, original.displayId, original.anchors, original.text,
                2L, original.items + (9 to item))
            ledger.observed(note)
            ledger.submitted(checkNotNull(ledger.submission(note, "click_node", click)))
        }
        assertEquals(2, dao.actionsForTask("task").distinctBy { it.targetKey }.size)
    }

    @Test fun resolvedIdAndComposerEvidenceDistinguishCommentTabFromSubmission() = runBlocking(Dispatchers.IO) {
        val ledger = book()
        val editor = page("一篇笔记", button = "评论")
        assertNull(ledger.submission(editor, "click_node", click))
        ledger.typed(editor, "已阅读")
        assertNull(ledger.submission(editor, "click_node", click, resolvedId = 4))
        val clicked = checkNotNull(ledger.submission(editor, "click_node", click))
        ledger.submitted(clicked)
        assertEquals("comment", clicked.actionType)
        val other = page("另一页", button = "评论", buttonY = 150)
        ledger.typed(other, "新草稿")
        assertNull(ledger.submission(other, "click_node", click))
        assertNull(ledger.submission(page("另一页", button = "评论 27"), "click_node", click))
        assertNull(ledger.submission(page("其他应用", owner = second), "click_node", click))
        assertEquals(1, dao.actionsForTask("task").size)
    }

    @Test fun unlabelledGestureNeedsARealReceiptMatchingDraftAndSingleRegistration() = runBlocking(Dispatchers.IO) {
        val ledger = book()
        val editor = page("绘画笔记", button = "")
        ledger.typed(editor, "谢谢分享")
        val pending = checkNotNull(ledger.submission(editor, "tap", tap))
        rejected { ledger.recordSubmission("comment", "绘画笔记", "谢谢分享") }
        ledger.submitted(pending)
        assertTrue(ledger.recent().isEmpty())
        rejected { ledger.recordSubmission("comment", "绘画笔记", "另一条内容") }
        rejected { ledger.recordSubmission("comment", "其他帖子", "谢谢分享") }
        rejected { ledger.recordSubmission("bad", "绘画笔记", "谢谢分享") }
        rejected { ledger.recordSubmission("comment", options.apiKey, "谢谢分享") }
        ledger.recordSubmission("comment", "绘画笔记", "谢谢分享")
        rejected { ledger.recordSubmission("comment", "绘画笔记", "谢谢分享") }
        assertTrue(ledger.recent().single().jsonPrimitive.content.contains("模型补记"))
        ledger.typed(editor, "谢谢分享")
        rejected { ledger.submission(editor, "tap", tap) }
    }

    @Test fun recordsPublishAndSendUsingLivePackageAndExistingEditorValue() = runBlocking(Dispatchers.IO) {
        val ledger = book()
        val publish = page("新内容", "发布", "正文", owner = second, activity = "PostEditor", hint = "正文输入")
        val send = page("甲同学", "发送", "你好", activity = "ChatActivity", hint = "消息")
        ledger.submitted(checkNotNull(ledger.submission(publish, "click_node", click)))
        ledger.submitted(checkNotNull(ledger.submission(send, "tap", tap)))
        assertEquals(listOf("publish", "send"), dao.actionsForTask("task").map { it.actionType })
        assertTrue("新内容" in book(owner = second).recent().single().jsonPrimitive.content)
        val messages = ledger.recent().single().jsonPrimitive.content
        assertTrue("甲同学" in messages && "你好" in messages && "正文" !in messages)
    }

    @Test fun replySummariesAreFilteredOnWriteAndAgainOnReadWithPackageDateAndCountLimits() =
        runBlocking(Dispatchers.IO) {
            val ledger = book(conversation = "甲\n" + options.token)
            ledger.recordReply("收到 " + options.apiKey, "reply_notification")
            ledger.recordReply("验证码 967857", "reply_ui")
            val rows = dao.actionsForTask("task")
            assertEquals(listOf("reply_notification", "reply_ui"), rows.map { it.actionType })
            for (row in rows) {
                assertFalse(row.toString().contains(options.token))
                assertFalse(row.toString().contains(options.apiKey))
                assertFalse(row.toString().contains("967857"))
                assertFalse(row.summary.contains('\n'))
            }
            val now = System.currentTimeMillis()
            val sample = rows.first()
            dao.addAction(sample.copy(id = 0, summary = "八天前", createdAt = now - 8L * 86_400_000L))
            dao.addAction(sample.copy(id = 0, summary = "其他应用", pkg = second))
            assertEquals(2, ledger.recent().size)
            repeat(12) { i ->
                dao.addAction(sample.copy(id = 0, summary = "第$i 条 " + options.apiKey, createdAt = now))
            }
            val recent = ledger.recent()
            assertEquals(10, recent.size)
            assertTrue("第11 条" in recent.first().jsonPrimitive.content)
            assertTrue("第2 条" in recent.last().jsonPrimitive.content)
            assertFalse(recent.toString().contains(options.apiKey))
        }
}
