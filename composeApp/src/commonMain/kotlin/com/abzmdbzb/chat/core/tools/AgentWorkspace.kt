package com.abzmdbzb.chat.core.tools

/** 当前 Agent 工作目录（由 AppController 根据设置同步；桌面工具用它解析相对路径）。 */
object AgentWorkspace {
    var root: String = ""
    /** 额外的 Skill 扫描目录（来自设置 skillsDir，留空则只扫默认目录）。 */
    var extraSkillsDir: String = ""
}