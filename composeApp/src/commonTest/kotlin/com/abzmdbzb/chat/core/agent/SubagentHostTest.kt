package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.AgentConfig
import com.abzmdbzb.chat.core.tools.ToolDef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SubagentHostTest {
    private fun input(
        parentMode: AgentAccessMode = AgentAccessMode.AUTO,
        task: String = "完成子任务",
        type: String = "general",
    ) = SubagentRunInput(
        task = task,
        typeInput = type,
        parentConversationId = "conv-1",
        workspaceDir = "/tmp/ws",
        parentModel = "model-x",
        parentAccessMode = parentMode,
    )

    @Test
    fun builtinCustomTypesAndPermissionCeilingEnforced() {
        val custom = listOf(AgentConfig(id = "reviewer", name = "代码审查员", systemPrompt = "只审查"))
        assertEquals("general", SubagentPolicy.resolveType("general", custom)?.id)
        assertEquals("explore", SubagentPolicy.resolveType("EXPLORE", custom)?.id)
        assertEquals("reviewer", SubagentPolicy.resolveType("reviewer", custom)?.id)
        assertEquals("reviewer", SubagentPolicy.resolveType("代码审查员", custom)?.id)
        assertEquals(null, SubagentPolicy.resolveType("missing", custom))

        assertEquals(AgentAccessMode.READ_ONLY, SubagentPolicy.effectiveAccessMode("explore", AgentAccessMode.AUTO, AgentAccessMode.AUTO))
        assertEquals(AgentAccessMode.READ_ONLY, SubagentPolicy.effectiveAccessMode("general", AgentAccessMode.READ_ONLY, AgentAccessMode.AUTO))
        assertEquals(AgentAccessMode.ASK, SubagentPolicy.effectiveAccessMode("general", AgentAccessMode.ASK, AgentAccessMode.AUTO))
        assertEquals(AgentAccessMode.ASK, SubagentPolicy.effectiveAccessMode("general", AgentAccessMode.AUTO, AgentAccessMode.ASK))
        assertEquals(AgentAccessMode.REVIEW, SubagentPolicy.effectiveAccessMode("general", AgentAccessMode.REVIEW, AgentAccessMode.AUTO))

        val tools = listOf(
            ToolDef("subagent", "", buildJsonObject {}),
            ToolDef("read_file", "", buildJsonObject {}, readOnly = true),
            ToolDef("write_file", "", buildJsonObject {}, requiresApproval = true, readOnly = false),
        )
        assertEquals(listOf("read_file"), SubagentPolicy.filterTools("explore", AgentAccessMode.AUTO, tools).map { it.name })
        assertEquals(listOf("read_file", "write_file"), SubagentPolicy.filterTools("general", AgentAccessMode.ASK, tools).map { it.name })
    }

    @Test
    fun subagentToolSchemaDeclaresExpectedContract() {
        val tool = subagentToolDef { buildJsonOutput("ok") }
        assertEquals("subagent", tool.name)
        assertTrue(tool.readOnly)
        assertFalse(tool.requiresApproval)
        assertTrue(tool.parameters.toString().contains("agent_type"))
        assertTrue(tool.parameters.toString().contains("run_in_background"))
        val output = tool.richHandler!!.invoke(buildJsonObject { })
        assertEquals("ok", output.text)
    }

    private fun buildJsonOutput(text: String) = com.abzmdbzb.chat.core.tools.ToolOutput(text)

    @Test
    fun foregroundRunReturnsResultAndTracksCompletion() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val host = SubagentHost(
                parentScope = scope,
                currentGlobalAccessMode = { AgentAccessMode.AUTO },
                runner = object : SubagentRunner {
                    override suspend fun run(
                        run: SubagentRunInfo,
                        agent: AgentConfig,
                        accessMode: AgentAccessMode,
                        report: (String, Int) -> Unit,
                    ): AgentRunResult {
                        report("执行中", 2)
                        return AgentRunResult(success = true, content = "子任务结论：OK", steps = 2)
                    }
                },
            )
            val handle = host.launch(input(AgentAccessMode.ASK, type = "general"), emptyList(), background = false)
            assertTrue(handle.success, handle.error)
            val result = withTimeout(5_000) { handle.awaitResult() }
            assertNotNull(result)
            assertEquals(SubagentRunStatus.COMPLETED, result.status)
            assertEquals("子任务结论：OK", result.result)
            assertEquals(2, result.toolCount)
            assertEquals(AgentAccessMode.ASK, result.accessMode)
            assertTrue(result.finishedAt > 0L)
            host.shutdown()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun backgroundRunReturnsImmediatelyAndDeliversResultOnCompletion() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val gate = CompletableDeferred<Unit>()
            val delivered = ArrayList<SubagentRunInfo>()
            val host = SubagentHost(
                parentScope = scope,
                currentGlobalAccessMode = { AgentAccessMode.ASK },
                runner = object : SubagentRunner {
                    override suspend fun run(
                        run: SubagentRunInfo,
                        agent: AgentConfig,
                        accessMode: AgentAccessMode,
                        report: (String, Int) -> Unit,
                    ): AgentRunResult {
                        gate.await()
                        return AgentRunResult(success = true, content = "后台结果已就绪")
                    }
                },
                onBackgroundResult = { info -> synchronized(delivered) { delivered += info } },
            )
            val handle = host.launch(input(type = "explore"), emptyList(), background = true)
            assertTrue(handle.success)
            assertEquals(SubagentRunStatus.RUNNING, host.getRun(handle.runId)?.status)
            assertTrue(delivered.isEmpty())
            gate.complete(Unit)
            val finished = withTimeout(5_000) { handle.awaitResult() }
            assertEquals(SubagentRunStatus.COMPLETED, finished?.status)
            assertEquals(1, delivered.size)
            assertEquals("后台结果已就绪", delivered.single().result)
            host.shutdown()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun unknownTypeConcurrencyLimitAndCancellationBehave() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val started = CompletableDeferred<Unit>()
            val host = SubagentHost(
                parentScope = scope,
                maxConcurrent = 1,
                currentGlobalAccessMode = { AgentAccessMode.AUTO },
                runner = object : SubagentRunner {
                    override suspend fun run(
                        run: SubagentRunInfo,
                        agent: AgentConfig,
                        accessMode: AgentAccessMode,
                        report: (String, Int) -> Unit,
                    ): AgentRunResult {
                        started.complete(Unit)
                        return awaitCancellation()
                    }
                },
            )
            val bad = host.launch(input(type = "nonexistent"), emptyList(), background = false)
            assertFalse(bad.success)
            assertTrue(bad.error!!.contains("未知子智能体类型"))

            val first = host.launch(input(), emptyList(), background = true)
            assertTrue(first.success)
            withTimeout(5_000) { started.await() }

            val second = host.launch(input(), emptyList(), background = true)
            assertFalse(second.success)
            assertTrue(second.error!!.contains("上限"))

            assertTrue(host.cancel(first.runId))
            assertEquals(SubagentRunStatus.CANCELLED, host.getRun(first.runId)?.status)
            withTimeout(5_000) { first.awaitResult() }
            assertEquals(SubagentRunStatus.CANCELLED, first.runId.let { host.getRun(it)?.status })
            host.shutdown()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellingCallerAwaitAlsoCancelsForegroundChild() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val started = CompletableDeferred<String>()
            val host = SubagentHost(
                parentScope = scope,
                currentGlobalAccessMode = { AgentAccessMode.AUTO },
                runner = object : SubagentRunner {
                    override suspend fun run(
                        run: SubagentRunInfo,
                        agent: AgentConfig,
                        accessMode: AgentAccessMode,
                        report: (String, Int) -> Unit,
                    ): AgentRunResult {
                        started.complete(run.id)
                        awaitCancellation()
                    }
                },
            )
            val handle = host.launch(input(), emptyList(), background = false)
            val childId = withTimeout(5_000) { started.await() }
            val waiter = async { handle.awaitResult() }
            delay(30)
            waiter.cancelAndJoin()
            withTimeout(5_000) {
                while (host.getRun(childId)?.status == SubagentRunStatus.RUNNING) delay(20)
            }
            assertEquals(SubagentRunStatus.CANCELLED, host.getRun(childId)?.status)
            host.shutdown()
        } finally {
            scope.cancel()
        }
    }
}
