package com.abzmdbzb.chat.core.tools

/** 当前 Agent 工作目录（由 AppController 根据设置同步；桌面工具用它解析相对路径）。 */
object AgentWorkspace {
    var root: String = ""
    /** 当前正在执行的 Agent 任务绑定的工作目录；非空时工具与提示词优先使用它，避免切到其他工作区后后台任务跑错目录。 */
    var runRoot: String = ""
    /** 实际生效的工作目录：运行中的任务使用任务启动时绑定的目录，其他场景使用当前界面工作区。 */
    val effectiveRoot: String get() = runRoot.ifBlank { root }
    /** 额外的 Skill 扫描目录（来自设置 skillsDir，留空则只扫默认目录）。 */
    var extraSkillsDir: String = ""
}