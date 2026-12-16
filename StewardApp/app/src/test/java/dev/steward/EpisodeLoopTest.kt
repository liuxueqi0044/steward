package dev.steward

import dev.steward.ui.UiUnconfirmed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class EpisodeLoopTest {
    private val options = Options(packages = setOf("dev.example.im"), ui = true, auto = true)
    private val pad = "update_scratchpad" to """{"plan":"读下一篇","notes":"已读第一篇"}"""
    private val read = "read_ui" to """{"package_name":"dev.example.im"}"""
    private val tap = "tap" to """{"x":7,"y":8}"""
    private val done = "finish" to """{"summary":"已核对"}"""
    private val reply = "reply_notification" to """{"text":"收到"}"""

    private suspend fun runTask(
        session: AgentSession,
        vararg calls: Pair<String, String>,
        tools: TaskTools = TaskTools { _, _ -> error("Unexpected external tool") }
    ): Decision {
        val loop = AgentLoop(options, messageTools + screenTools, tools, TaskTrace(), session)
        var index = 0
        val transcript = mutableListOf(buildJsonObject { put("role", "system"); put("content", "test") })
        return loop.run(transcript, buildJsonObject { }, summarize = { run, _ ->
            assertEquals("COMPACTING", run.status)
            assertEquals(run, session.run)
            "已交接"
        }) {
            val (name, args) = calls[index++]
            buildJsonObject {
                putJsonArray("choices") { addJsonObject { putJsonObject("message") {
                    put("role", "assistant")
                    putJsonArray("tool_calls") { addJsonObject {
                        put("id", "test-${session.run.episodeSteps}")
                        put("type", "function")
                        putJsonObject("function") { put("name", name); put("arguments", args) }
                    } }
                } } }
            }.toString()
        }
    }

    private suspend fun expectPark(code: String, block: suspend () -> Unit) {
        try { block(); fail("Expected $code") } catch (e: Park) { assertEquals(code, e.reason) }
    }

    @Test fun scratchpadChecksBothLengthsAndDoesNotResetOrAdvanceThePageStallGuard() = runBlocking {
        val spec = messageTools.single { it.name == "update_scratchpad" }
        val params = spec.schema.getValue("function").jsonObject["parameters"]!!.jsonObject
        assertEquals(setOf("notes", "plan"), params["required"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
        for (key in listOf("notes", "plan")) {
            assertEquals(2_000, params["properties"]!!.jsonObject[key]!!.jsonObject.number("maxLength"))
            val other = if (key == "notes") "plan" else "notes"
            spec.validate(buildJsonObject { put(key, "好".repeat(2_000)); put(other, "") })
            assertThrows(Park::class.java) {
                spec.validate(buildJsonObject { put(key, "好".repeat(2_001)); put(other, "") })
            }
        }
        val session = AgentSession(TaskRun("stall"))
        var reads = 0
        expectPark("PARKED_STALL") {
            runTask(session, read, read, pad, pad, read, pad, read) { name, _ ->
                assertEquals("read_ui", name)
                reads++
                Observation("同页", "unchanged")
            }
        }
        assertEquals(4, reads)
        assertEquals(7, session.run.totalSteps)
        assertEquals("读下一篇", session.run.planJson)
        assertEquals("已读第一篇", session.run.scratchpad)
    }

    @Test fun twoScratchpadLimitSurvivesEpisodeBoundary() = runBlocking {
        val session = AgentSession(TaskRun("scratch", maxEpisodes = 2, episodeSteps = 14, totalSteps = 14))
        expectPark("PARKED_STALL") { runTask(session, pad, pad, pad) }
        assertEquals(2, session.run.episode)
        assertEquals(0, session.run.episodeSteps)
        assertEquals(16, session.run.totalSteps)
        assertEquals(2, session.run.scratchStreak)
        assertEquals("已交接", session.run.episodeSummary)
    }

    @Test fun finishOrIgnoreCannotReportSuccessUntilAnUnconfirmedActionIsChecked() = runBlocking {
        for (terminal in listOf(done, "ignore" to "{}")) {
            val session = AgentSession(TaskRun("unknown"))
            val calls = mutableListOf<String>()
            val result = runTask(session, tap, terminal, read, done) { name, _ ->
                calls += name
                if (name == "tap") throw UiUnconfirmed("待核实")
                Observation("[Page] 已提交", "ok")
            }
            assertEquals(listOf("tap", "read_ui"), calls)
            assertEquals("finish", result.tool)
            assertEquals(4, session.run.totalSteps)
            assertFalse(session.run.pendingAction)
        }
    }

    @Test fun undeliveredImageAtBoundaryGetsANoteAndCallIdsCanRestartInANewEpisode() = runBlocking {
        val session = AgentSession(TaskRun("image", maxEpisodes = 2))
        val result = runTask(session, *Array(15) { read }, "see_screen" to "{}", done) { name, _ ->
            if (name == "read_ui") Observation("[Page] 文章", "page-${session.run.totalSteps}")
            else Observation("工作屏", "image", image = ScreenImage(ByteArray(100), "auto"))
        }
        assertEquals("finish", result.tool)
        assertTrue(session.run.episodeSummary.contains("画面尚未送达"))
        assertEquals(2, session.run.episode)
        assertFalse(session.run.toString().contains("base64"))
    }

    @Test fun cancellationLeavesDurableFenceAndRestartDoesNotReplay() = runBlocking {
        val session = AgentSession(TaskRun("fenced"))
        var attempts = 0
        try {
            runTask(session, tap) { _, _ ->
                attempts++
                assertTrue(session.run.pendingAction)
                assertEquals(1, session.run.totalSteps)
                throw CancellationException("cancel during an external action")
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertTrue(session.run.pendingAction)
        expectPark("EXECUTION_ERROR") {
            runTask(AgentSession(session.run), tap) { _, _ -> attempts++; Observation("重放", "bad") }
        }
        assertEquals(1, attempts)
    }

    @Test fun uncertainSubmissionBlocksFurtherWritesUntilReadAndReplyCannotReplayAcrossEpisodes() = runBlocking {
        val session = AgentSession(TaskRun("verification", maxEpisodes = 2, episodeSteps = 12, totalSteps = 12))
        val actions = mutableListOf<String>()
        val decision = runTask(session, tap, tap, read, reply, reply, done) { name, _ ->
            actions += name
            assertTrue(session.run.pendingAction)
            when (name) {
                "tap" -> throw UiUnconfirmed("待核实")
                "read_ui" -> Observation("[Page] 发送成功", "ok")
                "reply_notification" -> Observation("已提交", "replied")
                else -> error("unexpected tool")
            }
        }
        assertEquals(listOf("tap", "read_ui", "reply_notification"), actions)
        assertEquals("finish", decision.tool)
        assertEquals(2, session.run.episode)
        assertFalse(session.run.pendingAction)
        assertTrue(session.run.repliedNotification)
        assertEquals(18, session.run.totalSteps)
    }

    @Test fun closingStepPersistsTerminalResultAndNeverReplaysAClosedTask() = runBlocking {
        val finish = AgentSession(TaskRun("finished"))
        runTask(finish, read, "finish" to """{"summary":"结果，验证码 324498"}""") { _, _ ->
            Observation("当前页面\n[Page] dev.example.im / ListActivity (display=7)\n[#4] 保密内容", "page")
        }
        assertEquals("DONE", finish.run.status)
        assertEquals("结果，[验证信息已过滤]", finish.run.terminalResult)
        assertFalse(finish.run.toString().contains("保密内容"))
        assertTrue(finish.run.episodeTraceJson.contains("ListActivity"))
        expectPark("INTERRUPTED") { runTask(AgentSession(finish.run), tap) }
        val ignored = AgentSession(TaskRun("ignored"))
        runTask(ignored, "ignore" to "{}")
        assertEquals("DONE", ignored.run.status)
        assertTrue(ignored.run.terminalResult.contains("ignore"))
        val parked = AgentSession(TaskRun("handoff"))
        expectPark("NEEDS_PC") {
            runTask(parked, "save_to_pc_inbox" to """{"reason":"请接手","summary":"核对资料"}""")
        }
        assertEquals("PARKED", parked.run.status)
        assertEquals("请接手 · 核对资料", parked.run.terminalResult)
    }

    @Test fun serializedTextBoundaryIsStrictAndImageHistoryRetainsTheNewestTwoAcrossGroupedTurns() {
        fun text(length: Int) = buildJsonObject { put("role", "tool"); put("content", "页".repeat(length)) }
        val exact = EPISODE_CHAR_LIMIT - JsonArray(listOf(text(0))).toString().length
        assertFalse(exceedsEpisodeLimit(listOf(text(exact))))
        assertTrue(exceedsEpisodeLimit(listOf(text(exact + 1))))
        fun picture(id: String) = id to ScreenImage(id.toByteArray(), "low")
        val turns = mutableListOf<JsonObject>()
        appendScreenMessage(turns, listOf(picture("one"), picture("two")))
        turns += text(2)
        appendScreenMessage(turns, listOf(picture("three")))
        val labels = turns.filter { it.str("role") == "user" }.map { it["content"]!!.jsonArray.first().jsonObject.str("text") }
        assertTrue(labels[0].startsWith("see_screen two "))
        assertTrue(labels[1].startsWith("see_screen three "))
    }
}
