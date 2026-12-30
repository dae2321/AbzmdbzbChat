package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import com.abzmdbzb.chat.core.store.readTextFile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** `load_skill` 工具：按技能名称读取 SKILL.md 正文与目录资源清单，实现渐进式按需加载。 */
object SkillTools {
    /**
     * [scopedRoots] 非空时只扫描这些目录（模式会话隔离用），否则保持普通对话的全局/工作区/额外目录逻辑。
     */
    fun loadSkillDef(workspaceDir: () -> String, scopedRoots: (() -> List<String>)? = null): ToolDef = ToolDef(
        name = "load_skill",
        description = "加载一个技能（Skill）的完整说明与资源路径。系统提示中列出了可用技能名称；任务匹配某个技能时先调用本工具读取说明，再按步骤执行。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("name") {
                    put("type", "string")
                    put("description", "技能名称，例如 code-review")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("name")) })
        },
        handler = { args ->
            val name = (args["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
            if (name.isEmpty()) throw IllegalArgumentException("缺少技能名称参数 name")
            val workspace = workspaceDir().ifBlank { defaultWorkspaceDir() }
            val extra = AgentWorkspace.extraSkillsDir
            val roots = scopedRoots?.invoke()
            val all = if (roots != null) SkillCatalog.discoverRoots(roots) else SkillCatalog.discover(workspace, extra)
            val skill = if (roots != null) {
                SkillCatalog.findInRoots(name, roots)
            } else {
                SkillCatalog.find(name, workspace, extra)
            } ?: throw IllegalArgumentException(
                "未找到技能「$name」。可用技能：${all.joinToString("、") { it.name }.ifBlank { "无" }}"
            )
            val raw = readTextFile(skill.path) ?: throw IllegalArgumentException("无法读取技能文件：${skill.path}")
            val clipped = if (raw.length > MAX_SKILL_CHARS) {
                raw.take(MAX_SKILL_CHARS) + "\n…（技能说明过长，已截断，原长 ${raw.length} 字符）"
            } else raw
            val files = SkillCatalog.resourceFiles(skill)
            buildString {
                append("技能：").append(skill.name).append('\n')
                if (skill.description.isNotBlank()) append("描述：").append(skill.description).append('\n')
                append("技能目录：").append(skill.dir).append('\n')
                if (files.isNotEmpty()) {
                    append("技能目录内文件（可配合 read_file 使用绝对路径）：\n")
                    files.forEach { append("- ").append(it).append('\n') }
                }
                append("\n--- SKILL.md 正文 ---\n")
                append(clipped)
            }
        },
    )

    private const val MAX_SKILL_CHARS = 40_000
}