package com.abzmdbzb.chat.core.skill

import com.abzmdbzb.chat.core.store.listDirectory
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.readTextFile

/** 一个可被 Agent 按需加载的 Skill（目录内包含 SKILL.md）。 */
data class SkillInfo(
    val name: String,
    val description: String,
    /** SKILL.md 的绝对路径 */
    val path: String,
    /** 技能目录的绝对路径 */
    val dir: String,
    /** 扫描来源根目录 */
    val source: String,
)

/**
 * Skill 目录扫描与解析：兼容 YAML frontmatter（name / description），
 * 也兼容没有 frontmatter 时从一级标题与首段推断名称和描述。
 */
object SkillCatalog {
    private const val SKILL_FILE = "SKILL.md"
    private const val MAX_SKILL_DESCRIPTION = 300
    private const val MAX_RESOURCE_FILES = 80

    /** 默认扫描根目录：全局技能目录、工作区 .agents/skills 与 skills、额外自定义目录。 */
    fun defaultRoots(workspace: String, extraDir: String = "", includeGlobal: Boolean = true): List<String> {
        val roots = ArrayList<String>()
        if (includeGlobal) roots.add(platformDataDir().trimEnd('/', '\\') + "/skills")
        val ws = workspace.trim().trimEnd('/', '\\')
        if (ws.isNotEmpty()) {
            roots.add("$ws/.agents/skills")
            roots.add("$ws/skills")
        }
        val extra = expandHome(extraDir.trim())
        if (extra.isNotBlank()) roots.add(extra.trimEnd('/', '\\'))
        return roots.distinct()
    }

    fun discover(workspace: String, extraDir: String = "", includeGlobal: Boolean = true): List<SkillInfo> =
        discoverRoots(defaultRoots(workspace, extraDir, includeGlobal))

    /** 模式隔离 Skill 根目录：只包含模式专属目录与用户为该模式配置的目录，不含全局/工作区公共目录。 */
    fun modeRoots(modeId: String, extraDirs: List<String>): List<String> {
        val roots = ArrayList<String>()
        val safeId = modeId.trim().replace(Regex("""[^A-Za-z0-9._-]"""), "_").ifBlank { "mode" }
        val base = platformDataDir().trim().trimEnd('/', '\\')
        if (base.isNotEmpty()) roots.add("$base/modes/$safeId/skills")
        extraDirs.map { expandHome(it.trim()).trimEnd('/', '\\') }.filter { it.isNotEmpty() }.forEach { roots.add(it) }
        return roots.distinct()
    }

    /** 扫描指定根目录列表：每个子目录含 SKILL.md 即视为一个技能；根目录自身含 SKILL.md 也支持。 */
    fun discoverRoots(roots: List<String>): List<SkillInfo> {
        val result = ArrayList<SkillInfo>()
        val seen = HashSet<String>()
        for (root in roots) {
            val normalizedRoot = root.trim().trimEnd('/', '\\')
            if (normalizedRoot.isEmpty()) continue
            val entries = runCatching { listDirectory(normalizedRoot) }.getOrDefault(emptyList())
                .sortedBy { it.name.lowercase() }
            // 根目录自身就是一个技能目录
            val rootSkill = entries.firstOrNull { !it.isDirectory && it.name.equals(SKILL_FILE, ignoreCase = true) }
            if (rootSkill != null) {
                parseSkillDir(normalizedRoot, normalizedRoot)?.let { addUnique(result, seen, it) }
            }
            for (entry in entries) {
                if (!entry.isDirectory || entry.name.startsWith(".")) continue
                val skill = parseSkillDir(entry.path, normalizedRoot) ?: continue
                addUnique(result, seen, skill)
            }
        }
        return result
    }

    fun find(name: String, workspace: String, extraDir: String = ""): SkillInfo? =
        findInRoots(name, defaultRoots(workspace, extraDir, true))

    /** 只在给定根目录中查找技能（模式会话使用，避免回退到公共 Skill）。 */
    fun findInRoots(name: String, roots: List<String>): SkillInfo? {
        val key = name.trim()
        if (key.isEmpty()) return null
        val all = discoverRoots(roots)
        return all.firstOrNull { it.name.equals(key, ignoreCase = true) }
            ?: all.firstOrNull { it.dir.substringAfterLast('/').substringAfterLast('\\').equals(key, ignoreCase = true) }
    }

    fun readContent(skill: SkillInfo): String? = readTextFile(skill.path)

    /** 列出技能目录内可供参考/执行的资源文件（相对技能目录，最多 80 个）。 */
    fun resourceFiles(skill: SkillInfo): List<String> {
        val out = ArrayList<String>()
        fun walk(dir: String, prefix: String, depth: Int) {
            if (depth > 3 || out.size >= MAX_RESOURCE_FILES) return
            val entries = runCatching { listDirectory(dir) }.getOrDefault(emptyList())
                .sortedBy { it.name.lowercase() }
            for (e in entries) {
                if (out.size >= MAX_RESOURCE_FILES) return
                if (e.name.startsWith(".")) continue
                val rel = if (prefix.isEmpty()) e.name else "$prefix/${e.name}"
                if (e.isDirectory) walk(e.path, rel, depth + 1) else if (!e.name.equals(SKILL_FILE, ignoreCase = true)) {
                    out.add("$rel  ->  ${e.path}")
                }
            }
        }
        walk(skill.dir, "", 1)
        return out
    }

    fun indexPrompt(skills: List<SkillInfo>): String {
        if (skills.isEmpty()) return ""
        return buildString {
            append("可用技能（Skills）：\n")
            for (s in skills) {
                append("- ").append(s.name)
                if (s.description.isNotBlank()) append("：").append(s.description)
                append("\n")
            }
            append("使用规则：当任务匹配某个技能时，先调用 load_skill 工具读取该技能的完整说明，再严格按说明执行；")
            append("技能目录下的脚本与参考资料可配合文件工具按绝对路径读取。")
        }
    }

    private fun addUnique(result: MutableList<SkillInfo>, seen: MutableSet<String>, skill: SkillInfo) {
        if (seen.add(skill.name.lowercase())) result.add(skill)
    }

    private fun parseSkillDir(dir: String, source: String): SkillInfo? {
        val entries = runCatching { listDirectory(dir) }.getOrDefault(emptyList())
        val file = entries.firstOrNull { !it.isDirectory && it.name.equals(SKILL_FILE, ignoreCase = true) } ?: return null
        val text = readTextFile(file.path) ?: return null
        if (text.isBlank()) return null
        val folderName = dir.substringAfterLast('/').substringAfterLast('\\')
        return parseSkillText(text, file.path, dir, folderName, source)
    }

    internal fun parseSkillText(
        text: String,
        path: String,
        dir: String,
        folderName: String,
        source: String,
    ): SkillInfo? {
        val normalized = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        var name = ""
        var description = ""
        var body = normalized
        val lines = normalized.split("\n")
        if (lines.firstOrNull()?.trim() == "---") {
            var close = -1
            for (i in 1 until lines.size) {
                if (lines[i].trim() == "---") {
                    close = i
                    break
                }
            }
            if (close > 1) {
                var blockKey: String? = null
                val block = StringBuilder()
                fun flushBlock() {
                    if (blockKey == "description" && block.isNotEmpty() && description.isBlank()) {
                        description = block.toString().trim()
                    }
                    blockKey = null
                    block.clear()
                }
                for (i in 1 until close) {
                    val raw = lines[i]
                    if (raw.isBlank()) {
                        if (blockKey != null) block.append(' ')
                        continue
                    }
                    if ((raw.startsWith(" ") || raw.startsWith("\t")) && blockKey != null) {
                        block.append(' ').append(raw.trim())
                        continue
                    }
                    flushBlock()
                    val idx = raw.indexOf(':')
                    if (idx <= 0) continue
                    val key = raw.substring(0, idx).trim().lowercase()
                    val value = raw.substring(idx + 1).trim()
                    if (value == ">" || value == "|" || value == ">-" || value == "|-" || value.isEmpty()) {
                        blockKey = key
                        block.clear()
                    } else when (key) {
                        "name" -> name = unquote(value)
                        "description" -> description = unquote(value)
                    }
                }
                flushBlock()
                body = lines.drop(close + 1).joinToString("\n").trim()
            }
        }
        if (name.isBlank()) {
            name = body.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("# ") }
                ?.removePrefix("# ")?.trim().orEmpty()
        }
        if (name.isBlank()) name = folderName
        name = name.trim()
        if (name.isEmpty()) return null
        if (description.isBlank()) {
            description = body.lineSequence().map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("```") }
                .orEmpty()
        }
        description = description.replace(Regex("\\s+"), " ").trim().take(MAX_SKILL_DESCRIPTION)
        return SkillInfo(name, description, path, dir, source)
    }

    private fun unquote(value: String): String {
        val v = value.trim()
        return if (v.length >= 2 && ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'")))) {
            v.substring(1, v.length - 1)
        } else v
    }

    private fun expandHome(raw: String): String {
        if (raw == "~") return platformDataDir().substringBeforeLast('/').substringBeforeLast('\\')
        if (raw.startsWith("~/") || raw.startsWith("~\\")) {
            val home = platformDataDir().substringBeforeLast('/').substringBeforeLast('\\')
            return home + raw.substring(1)
        }
        return raw
    }
}