package dev.steward

import androidx.room.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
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
class FactMemoryTest {
    private lateinit var db: StewardDb
    private lateinit var ledger: Ledger
    private lateinit var memory: FactMemory
    private val pkg = "com.example.im"
    private val other = "com.example.office"
    private val chat = "张女士"
    private val options = Options(packages = setOf(pkg, other), apiKey = "fixture-magenta-value",
        token = "fixture-bridge-marker")

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), StewardDb::class.java)
            .addCallback(FactIndex).build()
        ledger = db.ledger()
        memory = FactMemory(ledger, options, pkg, chat)
    }

    @After fun close() = db.close()

    private fun args(
        content: String = "平时偏好珍珠奶茶", scope: String = "global",
        entity: String = "同事甲", key: String = "饮品", ttl: JsonElement? = null
    ) = buildJsonObject {
        put("scope", scope)
        put("entity", entity)
        put("fact_key", key)
        put("content", content)
        if (ttl != null) put("ttl_days", ttl)
    }

    @Test fun overwriteKeepsOneIdRefreshesIndexAndExpiresBeforePruning() = runBlocking(Dispatchers.IO) {
        assertEquals("remembered", memory.remember(args()).state)
        val old = checkNotNull(ledger.fact("global", "同事甲", "饮品"))
        assertEquals(90L * 86_400_000L, old.expiresAt - old.updatedAt)
        assertEquals(old.content, memory.recall("哪一种奶茶").single().jsonObject.str("content"))
        assertEquals("remembered", memory.remember(args("改为冰咖啡", ttl = JsonPrimitive(1))).state)
        val updated = checkNotNull(ledger.fact("global", "同事甲", "饮品"))
        assertEquals(old.id, updated.id)
        assertEquals(86_400_000L, updated.expiresAt - updated.updatedAt)
        assertTrue(memory.recall("奶茶").isEmpty())
        assertEquals("改为冰咖啡", memory.recall("咖啡").single().jsonObject.str("content"))
        ledger.putFact(updated.copy(expiresAt = System.currentTimeMillis() - 1))
        assertTrue(memory.recall("咖啡").isEmpty())
        assertNotNull(ledger.fact("global", "同事甲", "饮品"))
        ledger.prune(0L)
        assertNull(ledger.fact("global", "同事甲", "饮品"))
    }

    @Test fun writesAndSearchAreRestrictedToCurrentAuthorizedScopes() = runBlocking(Dispatchers.IO) {
        val valid = setOf("global", "app:$pkg", "chat:$pkg|$chat")
        for (scope in valid) assertEquals("remembered", memory.remember(args(scope = scope)).state)
        for (scope in listOf("global ", "*", "app:$other", "chat:$pkg|张", "chat:$pkg|$chat%", "chat:$other|$chat")) {
            assertEquals("fact-rejected", memory.remember(args(scope = scope)).state)
            assertNull(ledger.fact(scope, "同事甲", "饮品"))
        }
        FactMemory(ledger, options, other, chat).remember(args("别处的奶茶", "app:$other"))
        FactMemory(ledger, options, pkg, "张").remember(args("别人的奶茶", "chat:$pkg|张"))
        val rows = memory.recall("奶茶")
        assertEquals(valid, rows.map { it.jsonObject.str("scope") }.toSet())
        assertFalse(rows.toString().contains("别"))
        val blocked = FactMemory(ledger, options.copy(blocked = setOf(pkg)), pkg, chat)
        assertEquals("fact-rejected", blocked.remember(args(scope = "app:$pkg")).state)
        assertEquals("global", blocked.recall("奶茶").single().jsonObject.str("scope"))
        val blank = FactMemory(ledger, options, pkg, "")
        assertEquals("fact-rejected", blank.remember(args(scope = "chat:$pkg|")).state)
        assertTrue(blank.recall(" \" * : - ").isEmpty())
    }

    @Test fun noCredentialsInAnyFieldOrReceiptAndRecheckAfterSecretRotation() = runBlocking(Dispatchers.IO) {
        val secrets = listOf("验证码是 261729", "OTP 462199", "支付密码 184799", "API Key：abcdef",
            "Bearer my-opaque-value", "令牌值", "sk-0123456789abcdef12345678", options.apiKey, options.token,
            "eyJhbGciOiJub25lIn0.eyJmb28iOiJiYXIifQ.fixture", "UklGRg4AAABXRUJQVlA4",
            "data:image/png;base64,AAAA", "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABC", "A".repeat(512))
        for (value in secrets) {
            for (objectValue in listOf(args(value), args(entity = value), args(key = value))) {
                val result = memory.remember(objectValue)
                assertEquals("fact-rejected", result.state)
                assertFalse(result.text.contains(value))
            }
        }
        db.openHelper.writableDatabase.query("SELECT count(*) FROM memory_facts").use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
        assertEquals("remembered", memory.remember(args("爱喝奶茶 owner-rotation-fixture")).state)
        val changed = FactMemory(ledger, options.copy(token = "owner-rotation-fixture"), pkg, chat)
        assertTrue(changed.recall("奶茶").isEmpty())
    }

    @Test fun invalidArgumentsCannotOverwriteAValidFact() = runBlocking(Dispatchers.IO) {
        assertEquals("remembered", memory.remember(args(ttl = JsonPrimitive(365))).state)
        val expected = checkNotNull(ledger.fact("global", "同事甲", "饮品"))
        assertEquals(365L * 86_400_000L, expected.expiresAt - expected.updatedAt)
        val bad = listOf(JsonPrimitive(-1), JsonPrimitive(0), JsonPrimitive(366), JsonPrimitive(1.5),
            JsonPrimitive("1"), JsonPrimitive(false), JsonNull, JsonArray(emptyList()))
        for (ttl in bad) assertEquals("fact-rejected", memory.remember(args("新内容", ttl = ttl)).state)
        for (value in listOf(args(""), args("过".repeat(601)), args(entity = "名".repeat(81)),
            args(key = "键".repeat(65)), args("带\u0000控制字符"), JsonObject(args() - "entity"),
            JsonObject(args() + ("other" to JsonPrimitive("extra"))),
            JsonObject(args() + ("content" to JsonPrimitive(123))))) {
            assertEquals("fact-rejected", memory.remember(value).state)
        }
        assertEquals(expected, ledger.fact("global", "同事甲", "饮品"))
    }

    @Test fun matchRanksDistinctKeywordCoverageAboveRecencyAndConversationHints() = runBlocking(Dispatchers.IO) {
        memory.remember(args("爱喝无糖乌龙茶", key = "最相关"))
        repeat(8) { memory.remember(args("只买乌龙茶", key = "普通$it")) }
        memory.remember(args("只吃水果", entity = chat, key = "仅会话匹配"))
        val hits = memory.recall("帮我买无糖乌龙茶")
        assertEquals(5, hits.size)
        assertEquals("最相关", hits.first().jsonObject.str("fact_key"))
        assertTrue(hits.none { it.jsonObject.str("content").contains("水果") })
        assertEquals("仅会话匹配", memory.recall("").single().jsonObject.str("fact_key"))
        memory.remember(args("喜欢 Espresso 和可可", key = "咖啡"))
        val escaped = memory.recall("""ESPRESSO" OR NEAR ( ):* - '""")
        assertEquals("咖啡", escaped.first().jsonObject.str("fact_key"))
    }

    @Test fun serializedBudgetCountsEscapingAndNeverSplitsEmoji() = runBlocking(Dispatchers.IO) {
        repeat(8) {
            val text = "偏好无糖甜品" + "\"🍰\\\n".repeat(105)
            assertEquals("remembered", memory.remember(args(text, key = "菜单$it")).state)
        }
        val result = memory.recall("甜品")
        assertEquals(5, result.size)
        assertTrue(result.toString().length <= 1200)
        assertEquals(result, Json.parseToJsonElement(result.toString()))
        result.forEach {
            val value = it.jsonObject.str("content")
            assertTrue(value.endsWith("…"))
            assertEquals(value, value.encodeToByteArray().decodeToString())
        }
    }

    @Test fun longChineseQueryStillRecallsMiddleAndTailKeywordsAndMixedLatinTerms() = runBlocking(Dispatchers.IO) {
        assertEquals("remembered", memory.remember(args(
            content = "该方案基于Termux与Shizuku桥接安卓能力，工具包含android_logcat与phone_notify",
            scope = "app:$pkg", entity = "小红书笔记", key = "安卓Agent实现路线"
        )).state)
        val longQuery = "这是一个非常长的前置背景说明用于模拟真实用户在日常交流或者下发复杂自主任务时" +
            "先铺垫大量前提条件与只读约束禁止点赞收藏关注评论也不操作无关页面，" +
            "请核对关于小红书笔记里 Termux 和 Shizuku 实现路线的历史要点并在最后汇报。"
        val hits = memory.recall(longQuery)
        assertEquals(1, hits.size)
        assertEquals("安卓Agent实现路线", hits.single().jsonObject.str("fact_key"))
    }
}
