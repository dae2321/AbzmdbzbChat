package com.abzmdbzb.chat.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AgentLoopGuardTest {
    private fun args(raw: String) = Json.parseToJsonElement(raw).jsonObject

    @Test
    fun consecutiveIdenticalCallIsSkippedThenStopped() {
        val guard = AgentLoopGuard()
        val sig = AgentLoopGuard.signature("read_file", args("""{"path":"a.kt","max_lines":100}"""))
        assertEquals(AgentLoopGuard.Action.ALLOW, guard.check(sig).action)
        assertEquals(AgentLoopGuard.Action.SKIP, guard.check(sig).action)
        assertEquals(AgentLoopGuard.Action.STOP, guard.check(sig).action)
    }

    @Test
    fun differentArgumentsAreNotTreatedAsLoop() {
        val guard = AgentLoopGuard()
        val a = AgentLoopGuard.signature("read_file", args("""{"path":"a.kt"}"""))
        val b = AgentLoopGuard.signature("read_file", args("""{"path":"b.kt"}"""))
        assertEquals(AgentLoopGuard.Action.ALLOW, guard.check(a).action)
        assertEquals(AgentLoopGuard.Action.ALLOW, guard.check(b).action)
        assertEquals(AgentLoopGuard.Action.ALLOW, guard.check(a).action)
        assertEquals(AgentLoopGuard.Action.ALLOW, guard.check(b).action)
    }

    @Test
    fun progressResetsLoopDetection() {
        val guard = AgentLoopGuard()
        val sig = AgentLoopGuard.signature("terminal_run", args("""{"command":"gradlew test"}"""))
        assertEquals(AgentLoopGuard.Action.ALLOW, guard.check(sig).action)
        guard.onProgress() // 修改文件或其它成功变更后，允许重新跑同样的测试命令
        assertEquals(AgentLoopGuard.Action.ALLOW, guard.check(sig).action)
        assertEquals(AgentLoopGuard.Action.SKIP, guard.check(sig).action)
    }

    @Test
    fun signatureNormalizesKeyOrder() {
        val one = AgentLoopGuard.signature("read_file", args("""{"path":"a.kt","start_line":1}"""))
        val two = AgentLoopGuard.signature("read_file", args("""{"start_line":1,"path":"a.kt"}"""))
        assertEquals(one, two)
        assertTrue(one.startsWith("read_file|"))
    }

    @Test
    fun nestedArgumentOrderIsStableButArrayOrderMatters() {
        fun key(raw: String) = AgentLoopGuard.signature("write", args(raw))
        val a = key("""{"items":[{"a":1,"b":2},3]}""")
        assertEquals(a, key("""{"items":[{"b":2,"a":1},3]}"""))
        assertTrue(a != key("""{"items":[3,{"b":2,"a":1}]}"""))
        assertTrue(key("""{"a":1,"b":2}""") != key("""{"a=1,b":2}"""))
    }
}
