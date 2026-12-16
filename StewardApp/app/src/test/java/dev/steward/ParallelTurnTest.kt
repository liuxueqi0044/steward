package dev.steward

import dev.steward.ui.UiBlocked
import dev.steward.ui.UiUnavailable
import dev.steward.ui.UiUnconfirmed
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Script the model, but exercise the production envelope parser, tool loop and notification adapter. */
class ParallelTurnTest {
    private val options = Options(packages = setOf("com.example.im"), auto = true, ui = true)
    private val marker = "  synthetic-fixture\n\t\"测试\"  "
    private val read = """{"package_name":"com.example.im"}"""
    private val reply = """{"text":"收到"}"""
    private val trace = TaskTrace()
    private val transcript = mutableListOf<JsonObject>()
    private val requests = mutableListOf<List<JsonObject>>()

    private fun call(id: String, name: String, arguments: String = "{}") = buildJsonObject {
        put("type", "function")
        put("id", id)
        putJsonObject("function") {
            put("name", name)
            put("arguments", arguments)
        }
    }

    private fun turn(vararg calls: JsonObject) = buildJsonObject {
        put("role", "assistant")
        put("content", JsonNull)
        put("reasoning_content", marker)
        put("tool_calls", JsonArray(calls.toList()))
    }

    private fun finish(id: String = "done") = call(id, "finish", """{"summary":"核对完成"}""")

    private suspend fun runTurns(tools: TaskTools, vararg turns: JsonObject): Decision {
        val loop = AgentLoop(options, messageTools + screenTools, tools, trace)
        return loop.run(transcript) { messages ->
            val answer = turns[requests.size]
            requests += messages.map { it.jsonObject }
            buildJsonObject {
                putJsonArray("choices") { addJsonObject { put("message", answer) } }
            }.toString()
        }
    }

    /** Assert the exact assistant content followed immediately by one ordered result per ID. */
    private fun results(messages: List<JsonObject>, expected: JsonObject): List<String> {
        val calls = expected.getValue("tool_calls").jsonArray
        assertEquals(calls.size + 1, messages.size)
        assertEquals(expected, messages.first())
        assertEquals(marker, messages.first().str("reasoning_content"))
        return calls.mapIndexed { index, call ->
            val response = messages[index + 1]
            assertEquals("tool", response.str("role"))
            assertEquals(call.jsonObject.str("id"), response.str("tool_call_id"))
            response.str("content").also { assertTrue(it.isNotBlank()) }
        }
    }

    private suspend fun expectPark(reason: String, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected $reason")
        } catch (e: Park) {
            assertEquals(reason, e.reason)
        }
    }

    @Test fun repliesAndScreenOperationsRunInOrderWithOneVerbatimAssistantTurn() = runBlocking {
        val first = turn(call("z", "reply_notification", reply), call("a", "read_ui", read),
            call("m", "click_node", """{"id":3}"""))
        val end = turn(finish())
        val executed = mutableListOf<String>()
        val tools = AgentActions(TaskTools { name, _ ->
            executed += name
            Observation("操作 $name", "one-page")
        }, true) { text -> executed += text; true }
        assertEquals(Decision("finish", "核对完成"), runTurns(tools, first, end))
        assertEquals(listOf("收到", "read_ui", "click_node"), executed)
        assertEquals(2, requests.size)
        val feedback = results(requests[1], first)
        assertTrue(feedback.first().contains("已提交"))
        assertEquals(listOf("操作 read_ui", "操作 click_node"), feedback.drop(1))
        results(transcript.drop(requests[1].size), end)
        assertFalse((trace.steps + trace.observations + trace.screen).any { it.contains("synthetic-fixture") })
    }

    @Test fun changedPageSkipsStaleActionsAndPrematureFinishThenUsesTheNewPage() = runBlocking {
        val first = turn(call("read", "read_ui", read), call("go", "click_node", """{"id":4}"""),
            call("old", "tap", """{"x":20,"y":30}"""), finish("too-early"))
        val next = turn(call("new", "read_ui", read), finish())
        val executed = mutableListOf<String>()
        val tools = TaskTools { name, _ ->
            executed += name
            val state = if (executed.size == 1) "列表" else "详情"
            Observation("[Page] $state", state)
        }
        assertEquals(Decision("finish", "核对完成"), runTurns(tools, first, next))
        assertEquals(listOf("read_ui", "click_node", "read_ui"), executed)
        val feedback = results(requests[1], first)
        assertEquals("[Page] 详情", feedback[1])
        assertTrue(feedback.drop(2).all { it.contains("未执行") })
        assertEquals(2, results(transcript.drop(requests[1].size), next).size)
    }

    @Test fun temporarilyMissingNodeAllowsFreshObservationAndRecovery() = runBlocking {
        val first = turn(call("bad", "click_node", """{"id":4}"""), call("skip", "press_back"))
        val again = turn(call("retry", "read_ui", read))
        val executed = mutableListOf<String>()
        val tools = TaskTools { name, _ ->
            executed += name
            if (name == "click_node") throw UiUnavailable("控件已失效")
            Observation("[Page] 新窗口", "fresh")
        }
        assertEquals("finish", runTurns(tools, first, again, turn(finish())).tool)
        assertEquals(listOf("click_node", "read_ui"), executed)
        val feedback = results(requests[1], first)
        assertTrue(feedback.first().contains("控件已失效"))
        assertTrue(feedback.last().contains("未执行"))
        assertEquals(listOf("[Page] 新窗口"), results(requests[2].drop(requests[1].size), again))
    }

    @Test fun verificationCannotBeReclassifiedAsARetryOrSuccessfulFinish() = runBlocking {
        val first = turn(call("sensitive", "read_ui", read), call("no", "press_back"), finish())
        var attempts = 0
        expectPark("PARKED_VERIFY") {
            runTurns(TaskTools { _, _ -> attempts++; throw UiBlocked("敏感输入框") }, first)
        }
        assertEquals(1, attempts)
        assertEquals(1, requests.size)
        val feedback = results(transcript, first)
        assertTrue(feedback.first().contains("核验"))
        assertTrue(feedback.drop(1).all { it.contains("未执行") })
    }

    @Test fun ignoreRunsEarlierActionAndAcknowledgesTheSkippedTail() = runBlocking {
        val first = turn(call("one", "read_ui", read), call("end", "ignore"), call("skip", "press_back"))
        val executed = mutableListOf<String>()
        val result = runTurns(TaskTools { name, _ -> executed += name; Observation("已读", "page") }, first)
        assertEquals(Decision("ignore"), result)
        assertEquals(listOf("read_ui"), executed)
        assertTrue(results(transcript, first).last().contains("未执行"))
    }

    @Test fun handoffRetainsEarlierObservationsAndDoesNotRunLaterActions() = runBlocking {
        val first = turn(call("one", "read_ui", read),
            call("park", "save_to_pc_inbox", """{"reason":"缺少表格","summary":"请核对原件"}"""),
            call("skip", "reply_notification", reply))
        val executed = mutableListOf<String>()
        expectPark("NEEDS_PC") {
            runTurns(TaskTools { name, _ -> executed += name; Observation("已读", "page") }, first)
        }
        assertEquals(listOf("read_ui"), executed)
        assertEquals(listOf("已读"), trace.observations)
        assertTrue(results(transcript, first).last().contains("未执行"))
    }

    @Test fun separateToolIdsCannotSubmitTheSameNotificationTwice() = runBlocking {
        val first = turn(call("send", "reply_notification", reply), call("again", "reply_notification", reply),
            call("skip", "press_back"))
        val sent = mutableListOf<String>()
        val tools = AgentActions(TaskTools { _, _ -> error("Unexpected UI action") }, true) {
            text -> sent += text; true
        }
        assertEquals("finish", runTurns(tools, first, turn(finish())).tool)
        assertEquals(listOf("收到"), sent)
        val feedback = results(requests[1], first)
        assertTrue(feedback[1].contains("未再次发送"))
        assertTrue(feedback[2].contains("未执行"))
    }

    @Test fun oversizedBatchCannotExecuteMoreThanSixteenToolsButEveryIdGetsAResult() = runBlocking {
        // Distinct states avoid the independent three-stall guard. Keep the UI fingerprint stable.
        val batch = turn(*Array(41) { i ->
            if (i % 2 == 0) call("read_$i", "read_ui", read) else call("reply_$i", "reply_notification", reply)
        })
        var count = 0
        expectPark("STEP_LIMIT") {
            runTurns(TaskTools { name, _ -> count++; Observation("执行 $count", name) }, batch)
        }
        assertEquals(16, count)
        val feedback = results(transcript, batch)
        assertEquals((1..16).map { "执行 $it" }, feedback.take(16))
        assertTrue(feedback.drop(16).all { it.contains("未执行") })
    }

    @Test fun duplicateIdsWithinOneTurnAreRejectedBeforeAnySideEffects() = runBlocking {
        val first = turn(call("same", "reply_notification", reply), call("same", "ignore"))
        expectPark("INVALID_TOOL") {
            runTurns(TaskTools { _, _ -> error("Duplicate-ID turn must have no side effects") }, first)
        }
        assertTrue(transcript.isEmpty())
    }

    @Test fun uncertainEffectSkipsSiblingsAndReturnsToModelForVerification() = runBlocking {
        val first = turn(call("a", "click_node", """{"id":1}"""), call("b", "press_back"))
        val verify = turn(call("c", "read_ui", read))
        val sent = mutableListOf<String>()
        val done = runTurns(TaskTools { name, _ ->
            sent += name
            if (name == "click_node") throw UiUnconfirmed("应用已切页")
            Observation("[Page] 操作成功", "checked")
        }, first, verify, turn(finish()))
        assertEquals("finish", done.tool)
        assertEquals(listOf("click_node", "read_ui"), sent)
        val feedback = results(requests[1], first)
        assertTrue(feedback[0].contains("禁止重复提交"))
        assertTrue(feedback[1].contains("未执行"))
    }
}
