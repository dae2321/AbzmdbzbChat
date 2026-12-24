package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.store.fileExists
import com.abzmdbzb.chat.core.store.isDirectory
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.readTextFile

/** 一个已加载的项目指令文件。 */
data class InstructionFile(val path: String, val content: String)

/** 已加载的项目指令集合：全局 + 仓库根到工作目录逐级的 AGENTS.md / CLAUDE.md。 */
data class ProjectInstructions(
    val files: List<InstructionFile> = emptyList(),
    val text: String = "",
    val truncated: Boolean = false,
) {
    val isEmpty: Boolean get() = text.isBlank()
}

/**
 * 项目指令加载器（对齐 Codex 的 AGENTS.md 机制，并兼容 Claude 的 CLAUDE.md）：
 * 1. 全局指令：`<数据目录>/AGENTS.md`（如 `~/.abzmdbzb-chat/AGENTS.md`）；
 * 2. 项目指令：从工作目录向上找到最近的 Git 仓库根（含 `.git` 的目录；找不到则以工作目录为根），
 *    再从仓库根依次向下到工作目录，每层只取一个文件，优先级：
 *    `AGENTS.override.md` > `AGENTS.md` > `CLAUDE.md`；
 * 3. 层级越深（越靠近工作目录）的指令越后出现，便于覆盖上层约定；
 * 4. 单文件最多 [MAX_FILE_CHARS] 字符，总量最多 [MAX_TOTAL_CHARS] 字符，超出部分截断。
 */
object InstructionsLoader {
    const val MAX_FILE_CHARS = 24_000
    const val MAX_TOTAL_CHARS = 48_000
    const val GLOBAL_FILE = "AGENTS.md"
    private val CANDIDATES = listOf("AGENTS.override.md", "AGENTS.md", "CLAUDE.md")

    fun globalPath(): String = joinPath(platformDataDir(), GLOBAL_FILE)

    fun load(workspace: String, includeGlobal: Boolean = true): ProjectInstructions {
        val files = ArrayList<InstructionFile>()
        var truncated = false
        var total = 0

        fun addFile(path: String, raw: String) {
            val content = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').trim()
            if (content.isEmpty()) return
            var clipped = content
            if (clipped.length > MAX_FILE_CHARS) {
                clipped = clipped.take(MAX_FILE_CHARS) + "\n…（指令文件过长，已截断，原长 ${content.length} 字符）"
                truncated = true
            }
            val remaining = MAX_TOTAL_CHARS - total
            if (remaining <= 0) {
                truncated = true
                return
            }
            if (clipped.length > remaining) {
                clipped = clipped.take(remaining) + "\n…（项目指令总长度超限，已截断）"
                truncated = true
            }
            files.add(InstructionFile(path, clipped))
            total += clipped.length
        }

        if (includeGlobal) {
            val gp = globalPath()
            readTextFile(gp)?.let { addFile(gp, it) }
        }

        val ws = normalizeDir(workspace)
        if (ws.isNotEmpty()) {
            val chain = projectChain(ws)
            for (dir in chain) {
                for (name in CANDIDATES) {
                    val path = joinPath(dir, name)
                    val content = readTextFile(path) ?: continue
                    // 每层只取优先级最高的一个文件
                    addFile(path, content)
                    break
                }
            }
        }
        val text = buildString {
            for (f in files) {
                if (isNotEmpty()) append("\n\n")
                append("### ").append(f.path).append('\n').append(f.content)
            }
        }
        return ProjectInstructions(files, text, truncated)
    }

    /** 返回从仓库根（或工作目录自身）到工作目录的目录链，按由浅到深排序。 */
    internal fun projectChain(workspace: String): List<String> {
        val ws = normalizeDir(workspace)
        if (ws.isEmpty()) return emptyList()
        // 先向上找最近的 Git 仓库根（含 .git 的目录）
        val upward = ArrayList<String>()
        var cur: String? = ws
        var gitRoot: String? = null
        val visited = HashSet<String>()
        while (cur != null && visited.add(cur.lowercase())) {
            upward.add(cur)
            if (fileExists(joinPath(cur, ".git"))) {
                gitRoot = cur
                break
            }
            cur = parentDir(cur)
        }
        // 不在 Git 仓库中时只读取工作目录自身，避免误读上级目录的个人文件
        if (gitRoot == null) return listOf(ws)
        upward.reverse()
        return upward.filter { it == ws || isDirectory(it) }
    }

    internal fun normalizeDir(path: String): String {
        var p = path.trim().replace('\\', '/')
        while (p.length > 1 && p.endsWith("/") && !Regex("^[A-Za-z]:/$").matches(p)) p = p.dropLast(1)
        return p
    }

    internal fun parentDir(path: String): String? {
        val p = normalizeDir(path)
        if (p.isEmpty() || p == "/" || Regex("^[A-Za-z]:/$").matches(p)) return null
        val idx = p.lastIndexOf('/')
        if (idx < 0) return null
        if (idx == 0) return "/"
        val head = p.substring(0, idx)
        return if (Regex("^[A-Za-z]:$").matches(head)) "$head/" else head
    }

    internal fun joinPath(dir: String, name: String): String {
        val d = normalizeDir(dir)
        return when {
            d.isEmpty() -> name
            d == "/" -> "/$name"
            Regex("^[A-Za-z]:/$").matches(d) -> d + name
            else -> "$d/$name"
        }
    }
}