package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.agent.ToolRiskPolicy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ToolRiskPolicyTest {
    private fun args(vararg pairs: Pair<String, String>) =
        JsonObject(pairs.associate { (k, v) -> k to JsonPrimitive(v) })

    @Test
    fun destructiveCommandsAlwaysRequireUserConfirmation() {
        assertTrue(ToolRiskPolicy.requiresUserConfirmation("run_command", args("command" to "rm -rf ./build"), "E:/work"))
        assertTrue(ToolRiskPolicy.requiresUserConfirmation("terminal_run", args("command" to "Remove-Item -Recurse -Force out"), "E:/work"))
        assertTrue(ToolRiskPolicy.requiresUserConfirmation("run_command", args("command" to "git reset --hard HEAD~1"), "E:/work"))
    }

    @Test
    fun safeReadOnlyOrInWorkspaceOperationsCanBeReviewedByModel() {
        assertFalse(ToolRiskPolicy.requiresUserConfirmation("run_command", args("command" to "git status --short"), "E:/work"))
        assertFalse(ToolRiskPolicy.requiresUserConfirmation("write_file", args("path" to "E:/work/src/Main.kt"), "E:/work"))
    }

    @Test
    fun writesOutsideWorkspaceRequireUserConfirmation() {
        assertTrue(ToolRiskPolicy.requiresUserConfirmation("write_file", args("path" to "C:/Windows/System32/a.txt"), "E:/work"))
    }
}
