package dev.steward

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DailyBudgetTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun exhausted(block: () -> Unit) {
        assertEquals("DAILY_BUDGET", assertThrows(Park::class.java) { block() }.reason)
    }

    @Test fun concurrentRuntimeInstancesReserveOnlyTheAllowedCallsAndKeepEveryUsage() {
        val options = Options(dailyCallLimit = 9)
        val pool = Executors.newFixedThreadPool(6)
        val day = LocalDate.of(2026, 12, 16)
        val budgets = List(2) { DailyBudget(app, options) { day } }
        try {
            val attempts = List(36) { index ->
                pool.submit<Boolean> {
                    val budget = budgets[index % 2]
                    try {
                        val date = budget.beforeCall()
                        budget.record(date, 7L)
                        true
                    } catch (error: Park) {
                        assertEquals("DAILY_BUDGET", error.reason)
                        false
                    }
                }
            }
            assertEquals(9, attempts.count { it.get(10, TimeUnit.SECONDS) })
            exhausted { DailyBudget(app, options) { day }.beforeCall() }
            exhausted { DailyBudget(app, Options(dailyTokenBudget = 63L)) { day }.beforeCall() }
            assertEquals(day.toString(), DailyBudget(app, Options(dailyTokenBudget = 64L)) { day }.beforeCall())
        } finally { pool.shutdownNow() }
    }

    @Test fun lateUsageIsChargedToTheRequestDateAndCannotResetTheNewDay() {
        val end = LocalDate.of(2026, 12, 31)
        var today = end
        val options = Options(dailyCallLimit = 2, dailyTokenBudget = 50L)
        val budget = DailyBudget(app, options) { today }
        val late = budget.beforeCall()
        today = end.plusDays(1)
        val current = budget.beforeCall()
        assertEquals("2027-01-01", current)
        budget.record(current, 40L)
        budget.record(late, 50L)
        assertEquals(current, budget.beforeCall())
        exhausted { budget.beforeCall() }
        exhausted { DailyBudget(app, options) { end }.beforeCall() }
        budget.record(current, 10L)
        exhausted { DailyBudget(app, options.copy(dailyCallLimit = 5)) { today }.beforeCall() }
        today = today.plusDays(1)
        assertEquals("2027-01-02", budget.beforeCall())
    }

    @Test fun negativeUsageAndLongOverflowCannotRefundTokens() {
        val budget = DailyBudget(app, Options(dailyTokenBudget = Long.MAX_VALUE))
        val date = budget.beforeCall()
        budget.record(date, 5L)
        budget.record(date, -7L)
        budget.record(date, Long.MAX_VALUE)
        exhausted { budget.beforeCall() }
    }

    private fun withModel(options: Options, test: (MockWebServer, DecisionEngine) -> Unit) {
        val server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val http = client().newBuilder().proxy(Proxy.NO_PROXY).build()
            val endpoint = "http://127.0.0.1:" + server.port + "/chat/completions"
            test(server, DecisionEngine(http, options, endpoint, budget = DailyBudget(app, options)))
        } finally { server.shutdown() }
    }

    private fun DecisionEngine.navigate() = runBlocking { chooseLabel("查看", listOf("详情"), emptyList()) }

    @Test fun navigationAndNotificationShareActualReportedUsageAndStopBeforeAnotherPost() {
        val pkg = "com.example.im"
        val options = Options(packages = setOf(pkg), auto = true, apiKey = "test-key", dailyTokenBudget = 100L)
        withModel(options) { server, engine ->
            server.enqueue(MockResponse().setBody("""{"usage":{"total_tokens":65},"choices":[{"finish_reason":"tool_calls",
                "message":{"role":"assistant","content":null,"tool_calls":[{"id":"c1","type":"function",
                "function":{"name":"choose","arguments":"{\"label\":\"详情\"}"}}]}}]}"""))
            server.enqueue(MockResponse().setBody("""{"usage":{"total_tokens":35},"choices":[{"finish_reason":"tool_calls",
                "message":{"role":"assistant","content":null,"tool_calls":[{"id":"c2","type":"function",
                "function":{"name":"finish","arguments":"{\"summary\":\"已核实\"}"}}]}}]}"""))
            server.enqueue(MockResponse().setResponseCode(500))
            assertEquals("详情", engine.navigate())
            val result = runBlocking {
                engine.decide(listOf("核实"), null, pkg, "测试", 0,
                    TaskTools { _, _ -> error("unexpected action") }, TaskTrace())
            }
            assertEquals(Decision("finish", "已核实"), result)
            exhausted { engine.navigate() }
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun aFailedHttpRequestStillUsesTheLastCall() {
        withModel(Options(apiKey = "test-key", dailyCallLimit = 1)) { server, engine ->
            repeat(2) { server.enqueue(MockResponse().setResponseCode(503)) }
            assertThrows(IOException::class.java) { engine.navigate() }
            exhausted { engine.navigate() }
            assertEquals(1, server.requestCount)
        }
    }
}
