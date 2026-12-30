package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.AgentConfig
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** 子智能体子任务执行器：由 AppController 提供基于 AgentRuntime 的实现，便于单元测试替换。 */
interface SubagentRunner {
    suspend fun run(
        run: SubagentRunInfo,
        agent: AgentConfig,
        accessMode: AgentAccessMode,
        report: (progress: String, toolCountDelta: Int) -> Unit,
    ): AgentRunResult
}

/** 子智能体生命周期管理：并发上限、前台等待、后台运行、取消、状态跟踪与后台结果回传。 */
class SubagentHost(
    parentScope: CoroutineScope,
    private val maxConcurrent: Int = 4,
    private val currentGlobalAccessMode: () -> AgentAccessMode,
    private val runner: SubagentRunner,
    private val onRunsChanged: (List<SubagentRunInfo>) -> Unit = {},
    private val onBackgroundResult: suspend (SubagentRunInfo) -> Unit = {},
) {
    private val lock = Any()
    private val supervisor = SupervisorJob(parentScope.coroutineContext[Job])
    private val hostScope = CoroutineScope(supervisor + Dispatchers.Default)
    private val runs = LinkedHashMap<String, SubagentRunInfo>()
    private val jobs = HashMap<String, Job>()
    private var closed = false

    inner class SubagentHandle internal constructor(
        val runId: String,
        val run: SubagentRunInfo?,
        val error: String?,
        private val job: Job?,
    ) {
        val success: Boolean get() = error == null && runId.isNotBlank()

        suspend fun awaitResult(): SubagentRunInfo? {
            val j = job ?: return run
            try {
                j.join()
            } catch (ce: CancellationException) {
                cancel(runId, "父任务已取消")
                throw ce
            }
            return getRun(runId)
        }
    }

    fun listRuns(): List<SubagentRunInfo> = synchronized(lock) {
        runs.values.sortedByDescending { it.startedAt }
    }

    fun getRun(id: String): SubagentRunInfo? = synchronized(lock) { runs[id] }

    fun launch(
        input: SubagentRunInput,
        customAgents: List<AgentConfig>,
        background: Boolean,
    ): SubagentHandle {
        val task = input.task.trim()
        if (task.isEmpty()) return SubagentHandle("", null, "子任务 task 不能为空。", null)
        if (closed) return SubagentHandle("", null, "子智能体宿主已关闭。", null)
        val agent = SubagentPolicy.resolveType(input.typeInput, customAgents)
            ?: return SubagentHandle(
                "", null,
                "未知子智能体类型「${input.typeInput}」，可用：${SubagentPolicy.typeOptionsDescription(customAgents)}。",
                null,
            )
        val accessMode = SubagentPolicy.effectiveAccessMode(agent.id, input.parentAccessMode, currentGlobalAccessMode())

        synchronized(lock) {
            if (closed) return SubagentHandle("", null, "子智能体宿主已关闭。", null)
            val runningCount = runs.values.count { it.status == SubagentRunStatus.RUNNING && jobs[it.id]?.isCompleted == false }
            if (runningCount >= maxConcurrent) {
                return SubagentHandle("", null, "同时运行的子智能体已达上限（$maxConcurrent 个），请等待部分子任务完成后再试。", null)
            }
        }

        val runId = newId("sub")
        val initial = SubagentRunInfo(
            id = runId,
            parentConversationId = input.parentConversationId,
            parentToolCallId = input.parentToolCallId,
            typeId = agent.id,
            typeName = if (agent.name == agent.id) agent.name else "${agent.name} (${agent.id})",
            task = task,
            workspaceDir = input.workspaceDir,
            model = input.parentModel,
            accessMode = accessMode,
            background = background,
            modeId = input.parentModeId,
        )
        val job = hostScope.launch(start = CoroutineStart.LAZY) {
            executeRun(runId, agent, accessMode)
        }
        synchronized(lock) {
            runs[runId] = initial
            jobs[runId] = job
        }
        val parentJob = input.parentJob
        if (parentJob != null) {
            val handle = parentJob.invokeOnCompletion { cause ->
                if (cause is CancellationException || (!background && cause != null)) {
                    cancel(runId, "父任务已取消")
                }
            }
            job.invokeOnCompletion { handle.dispose() }
        }
        job.start()
        notifyChanged()
        return SubagentHandle(runId, initial, null, job)
    }

    fun cancel(runId: String, reason: String = "已取消"): Boolean {
        val job: Job?
        val updated: SubagentRunInfo?
        synchronized(lock) {
            val current = runs[runId] ?: return false
            if (current.status != SubagentRunStatus.RUNNING) return false
            job = jobs[runId]
            updated = current.copy(status = SubagentRunStatus.CANCELLED, progress = reason, error = reason, finishedAt = nowMillis())
            runs[runId] = updated!!
        }
        job?.cancel(CancellationException(reason))
        notifyChanged()
        return true
    }

    fun cancelForConversation(conversationId: String) {
        val ids = synchronized(lock) {
            runs.values.filter { it.parentConversationId == conversationId && it.status == SubagentRunStatus.RUNNING }.map { it.id }
        }
        ids.forEach { cancel(it, "父会话任务已停止") }
    }

    fun shutdown() {
        synchronized(lock) { closed = true }
        supervisor.cancel()
        val cancelled = ArrayList<SubagentRunInfo>()
        synchronized(lock) {
            runs.entries.forEach { (id, r) ->
                if (r.status == SubagentRunStatus.RUNNING) {
                    val next = r.copy(status = SubagentRunStatus.CANCELLED, progress = "已取消", finishedAt = nowMillis())
                    runs[id] = next
                    cancelled += next
                }
            }
            jobs.clear()
        }
        if (cancelled.isNotEmpty()) notifyChanged()
    }

    private fun reportProgress(runId: String, progress: String, toolCountDelta: Int) {
        synchronized(lock) {
            val current = runs[runId] ?: return
            if (current.status != SubagentRunStatus.RUNNING) return
            runs[runId] = current.copy(
                progress = progress.take(120),
                toolCount = (current.toolCount + toolCountDelta).coerceAtLeast(0),
            )
        }
        notifyChanged()
    }

    private suspend fun executeRun(runId: String, agent: AgentConfig, accessMode: AgentAccessMode) {
        val initial = getRun(runId) ?: return
        var completedInfo: SubagentRunInfo? = null
        try {
            val result = runner.run(initial, agent, accessMode) { progress, delta ->
                reportProgress(runId, progress, delta)
            }
            val finalInfo = finishRun(
                runId,
                if (result.success) SubagentRunStatus.COMPLETED else SubagentRunStatus.FAILED,
                result.content,
                result.error,
                if (result.success) "已完成" else "未完成",
            )
            completedInfo = finalInfo
        } catch (ce: CancellationException) {
            finishRun(runId, SubagentRunStatus.CANCELLED, "", ce.message ?: "已取消", ce.message ?: "已取消")
            throw ce
        } catch (t: Throwable) {
            val finalInfo = finishRun(runId, SubagentRunStatus.FAILED, "", t.message ?: "子智能体运行异常", "执行失败")
            completedInfo = finalInfo
        } finally {
            synchronized(lock) { jobs.remove(runId) }
        }
        val toDeliver = completedInfo
        if (toDeliver != null && toDeliver.background && toDeliver.status != SubagentRunStatus.CANCELLED) {
            try {
                onBackgroundResult(toDeliver)
            } catch (ce: CancellationException) {
                // 后台回传取消时不再抛出，保持子任务已落库的状态。
            } catch (_: Throwable) {
            }
        }
    }

    private fun finishRun(
        runId: String,
        status: SubagentRunStatus,
        result: String,
        error: String?,
        progress: String,
    ): SubagentRunInfo? {
        val finalInfo: SubagentRunInfo
        synchronized(lock) {
            val current = runs[runId] ?: return null
            finalInfo = if (current.status == SubagentRunStatus.CANCELLED && status != SubagentRunStatus.CANCELLED) {
                current
            } else {
                current.copy(
                    status = status,
                    progress = progress,
                    result = result,
                    error = error,
                    finishedAt = nowMillis(),
                )
            }
            runs[runId] = finalInfo
            pruneLocked()
        }
        notifyChanged()
        return finalInfo
    }

    private fun pruneLocked() {
        val completed = runs.values.filter { it.status != SubagentRunStatus.RUNNING }.sortedByDescending { it.startedAt }
        completed.drop(50).forEach { runs.remove(it.id) }
    }

    private fun notifyChanged() {
        onRunsChanged(listRuns())
    }
}
