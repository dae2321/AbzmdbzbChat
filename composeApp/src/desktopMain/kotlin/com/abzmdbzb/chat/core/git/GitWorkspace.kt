package com.abzmdbzb.chat.core.git

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal enum class GitArea { WORKTREE, INDEX, CONFLICT }

internal data class GitEntry(
    val area: GitArea,
    val code: String,
    val path: String,
    val previousPath: String? = null,
    val indexVersion: String = "",
    val submodule: Boolean = false,
) {
    val paths: List<String> get() = if (previousPath == null || code != "R") listOf(path) else listOf(previousPath, path)
    val label: String get() = when (code) {
        "M" -> "修改"
        "A" -> "新增"
        "D" -> "删除"
        "R" -> "重命名"
        "C" -> "复制"
        "T" -> "类型变更"
        "?" -> "未跟踪"
        else -> if (area == GitArea.CONFLICT) "冲突" else code
    }
}

internal data class GitSnapshot(
    val root: File,
    val branch: String,
    val head: String?,
    val items: List<GitEntry>,
    val operation: String? = null,
) {
    val staged = items.filter { it.area == GitArea.INDEX }
    val detached get() = branch == "(detached)"
    val branchLabel get() = if (detached) "分离 HEAD · " + head.orEmpty().take(9) else branch
    val commitBlocked: String? get() = when {
        items.any { it.area == GitArea.CONFLICT } -> "存在未解决的冲突，请先在终端或编辑器中处理。"
        operation != null -> "仓库正在进行" + operation + "，请先在终端中完成该操作。"
        staged.isEmpty() -> "请先暂存需要提交的文件。"
        else -> null
    }
}

internal data class GitPatch(
    val entry: GitEntry,
    val text: String,
    val binary: Boolean,
    val truncated: Boolean,
    val digest: String,
    val blocked: String? = null,
)

internal class GitWorkspace(private val directory: File, private val executable: File? = findGit()) {
    fun worktrees(): List<Pair<String, String>> {
        val result = run(directory, "worktree", "list", "--porcelain", "-z", limit = 1024 * 1024)
        check(!result.truncated && result.text.endsWith("\u0000\u0000")) { "工作树清单不完整" }
        return result.text.split("\u0000\u0000").filter { it.isNotBlank() }.map { record ->
            val fields = record.split('\u0000')
            val path = fields.first().removePrefix("worktree ")
            val branch = fields.firstOrNull { it.startsWith("branch ") }?.removePrefix("branch ")?.removePrefix("refs/heads/")
            val head = fields.firstOrNull { it.startsWith("HEAD ") }?.removePrefix("HEAD ")?.take(9)
            val label = buildList {
                add(branch ?: if ("bare" in fields) "裸仓库" else "分离 HEAD")
                if (head != null && head.any { it != '0' }) add(head)
                if (fields.any { it.substringBefore(' ') == "locked" }) add("已锁定")
                if (fields.any { it.substringBefore(' ') == "prunable" }) add("可清理")
            }
            path to label.joinToString(" · ")
        }
    }

    /** 相对 HEAD 的新增/删除行数（不含未跟踪二进制文件行）；无 HEAD 提交时退回暂存区差异。 */
    fun numStat(root: File): Pair<Int, Int> {
        val out = runCatching { run(root, "diff", "--numstat", "HEAD", allowDifference = true) }
            .getOrElse { run(root, "diff", "--numstat", allowDifference = true) }
        var added = 0
        var removed = 0
        for (line in out.text.lineSequence()) {
            if (line.isBlank()) continue
            val cols = line.split('\t')
            added += cols.getOrNull(0)?.toIntOrNull() ?: 0
            removed += cols.getOrNull(1)?.toIntOrNull() ?: 0
        }
        return added to removed
    }

    fun status(): GitSnapshot {
        check(directory.isDirectory) { "工作区目录不存在，请先选择本地项目。" }
        val location = run(directory, "rev-parse", "--show-toplevel", "--absolute-git-dir").text.trimEnd('\n', '\r').lines()
        check(location.size == 2) { "无法确认 Git 工作区路径。" }
        val root = File(location[0]).canonicalFile
        val gitDir = File(location[1])
        check(directory.canonicalFile.toPath().startsWith(root.toPath()) && gitDir.isDirectory) { "项目路径与仓库不一致，请刷新。" }
        val result = run(root, "status", "--porcelain=v2", "--branch", "-z", "--untracked-files=all", "--find-renames")
        check(!result.truncated && result.text.endsWith('\u0000')) { "仓库状态过大或返回不完整，无法安全操作。请在终端查看。" }
        val records = result.text.splitToSequence('\u0000').iterator()
        val files = ArrayList<GitEntry>()
        var branch = ""
        var oid = ""
        while (records.hasNext()) {
            val raw = records.next()
            when {
                raw.startsWith("# branch.oid ") -> oid = raw.removePrefix("# branch.oid ")
                raw.startsWith("# branch.head ") -> branch = raw.removePrefix("# branch.head ")
                raw.startsWith("# ") || raw.isEmpty() -> continue
                raw.startsWith("? ") -> {
                    val path = raw.substring(2)
                    files += GitEntry(GitArea.WORKTREE, "?", path, submodule = path.endsWith('/'))
                }
                raw.startsWith("u ") -> {
                    val fields = raw.split(' ', limit = 11)
                    check(fields.size == 11) { "Git 返回的冲突文件记录不完整。" }
                    files += GitEntry(GitArea.CONFLICT, fields[1], fields.last())
                }
                raw.startsWith("1 ") || raw.startsWith("2 ") -> {
                    val renamed = raw[0] == '2'
                    val count = if (renamed) 10 else 9
                    val fields = raw.split(' ', limit = count)
                    check(fields.size == count && fields[1].length == 2) { "Git 文件状态记录不完整。" }
                    val previous = if (renamed) records.next() else null
                    val indexVersion = fields[4] + ":" + fields[7]
                    val submodule = fields[2].startsWith("S")
                    for (i in 0..1) {
                        val code = fields[1][i]
                        if (code == '.') continue
                        files += GitEntry(if (i == 0) GitArea.INDEX else GitArea.WORKTREE, code.toString(),
                            fields.last(), previous.takeIf { code == 'R' || code == 'C' }, indexVersion, submodule)
                    }
                }
                else -> error("无法识别 Git 文件状态，请在终端检查仓库。")
            }
        }
        check(branch.isNotBlank() && oid.isNotBlank()) { "没有取得当前分支信息，请刷新。" }
        val operation = when {
            gitDir.resolve("rebase-merge").exists() || gitDir.resolve("rebase-apply").exists() -> "变基"
            gitDir.resolve("MERGE_HEAD").exists() -> "合并"
            gitDir.resolve("CHERRY_PICK_HEAD").exists() -> "拣选提交"
            gitDir.resolve("REVERT_HEAD").exists() -> "还原提交"
            gitDir.resolve("sequencer").exists() -> "多步操作"
            else -> null
        }
        return GitSnapshot(root, branch, oid.takeUnless { it == "(initial)" }, files, operation)
    }

    fun preview(state: GitSnapshot, entry: GitEntry): GitPatch {
        check(entry in state.items && directory.canonicalFile.toPath().startsWith(state.root.toPath())) { REFRESH }
        if (entry.submodule) return GitPatch(entry, "", false, false, "", "子模块或嵌套仓库请在其项目目录中单独审阅。")
        val path = state.root.resolve(entry.path)
        if (entry.area == GitArea.WORKTREE && entry.code == "?") {
            check(!Files.isDirectory(path.toPath(), LinkOption.NOFOLLOW_LINKS)) { REFRESH }
        }
        val args = mutableListOf("diff", "--no-color", "--no-ext-diff", "--no-textconv", "--full-index", "--no-relative")
        when {
            entry.code == "?" -> args.addAll(listOf("--no-index", "--", "/dev/null", entry.path))
            else -> {
                if (entry.area == GitArea.INDEX) args += "--cached"
                if (entry.previousPath != null) args += "--find-renames"
                args += "--"
                args += entry.paths
            }
        }
        val diff = run(state.root, *args.toTypedArray(), limit = 256 * 1024, allowDifference = entry.code == "?")
        val binary = diff.text.lineSequence().any { it.startsWith("Binary files ") || it == "GIT binary patch" }
        val blocked = when {
            entry.area == GitArea.CONFLICT -> "存在合并冲突，请先在编辑器或终端中解决。"
            entry.paths.any { selected -> state.items.any { it.area == entry.area && it.path.startsWith("$selected/") } } ->
                "该路径还包含其他改动，请在终端中逐项处理。"
            diff.text.isEmpty() -> "文件状态已变化或没有可预览的差异，请刷新。"
            else -> null
        }
        return GitPatch(entry, diff.text, binary, diff.truncated, diff.digest, blocked)
    }

    private fun verify(state: GitSnapshot): GitSnapshot {
        val current = status()
        check(state.root == current.root && state.head == current.head && state.branch == current.branch &&
            state.operation == current.operation && state.staged == current.staged) { REFRESH }
        return current
    }

    fun toggle(state: GitSnapshot, patch: GitPatch) = synchronized(writeLock) {
        val entry = patch.entry
        patch.blocked?.let { error(it) }
        val current = verify(state)
        val latest = preview(current, entry)
        check(latest.blocked == null && latest.digest == patch.digest) { REFRESH }
        val action = when (entry.area) {
            GitArea.CONFLICT -> error("请先处理冲突。")
            GitArea.WORKTREE -> if (entry.code == "D") listOf("add", "--update") else listOf("add")
            GitArea.INDEX -> if (current.head == null) listOf("rm", "--cached") else listOf("restore", "--staged")
        }
        run(current.root, *(action + "--" + entry.paths).toTypedArray(), write = true)
        Unit
    }

    fun commit(state: GitSnapshot, message: String): String = synchronized(writeLock) {
        check(message.isNotBlank() && '\u0000' !in message) { "请输入有效的提交说明。" }
        state.commitBlocked?.let { error(it) }
        val current = verify(state)
        current.commitBlocked?.let { error(it) }
        run(current.root, "commit", "--file=-", input = message.trim() + "\n", write = true)
        val id = run(current.root, "rev-parse", "--verify", "HEAD").text.trim()
        check(id.isNotBlank() && id != current.head) { "提交命令已结束，请刷新核对提交记录，不要重复提交。" }
        id.take(12)
    }

    private data class Output(val text: String, val truncated: Boolean, val digest: String)

    private fun collect(input: InputStream, limit: Int): FutureTask<Output> {
        val task = FutureTask {
            val hash = MessageDigest.getInstance("SHA-256")
            val bytes = ByteArrayOutputStream()
            var truncated = false
            input.use {
                val buffer = ByteArray(16384)
                while (true) {
                    val n = it.read(buffer)
                    if (n == -1) break
                    hash.update(buffer, 0, n)
                    val size = minOf(n, limit - bytes.size())
                    bytes.write(buffer, 0, size)
                    if (size < n) truncated = true
                }
            }
            Output(bytes.toString(Charsets.UTF_8), truncated, java.util.Base64.getEncoder().encodeToString(hash.digest()))
        }
        thread(isDaemon = true, name = "git-output") { task.run() }
        return task
    }

    private fun run(
        root: File,
        vararg args: String,
        limit: Int = 8 * 1024 * 1024,
        allowDifference: Boolean = false,
        input: String? = null,
        write: Boolean = false,
    ): Output {
        val git = executable?.takeIf { it.isFile } ?: error("找不到 Git。请安装 Git for Windows 并加入 PATH，然后重试。")
        val command = listOf(git.absolutePath, "--no-pager", "--literal-pathspecs", "-c", "core.quotepath=false",
            "-c", "color.ui=false", "-c", "core.fsmonitor=false") + args
        val builder = ProcessBuilder(command).directory(root)
        with(builder.environment()) {
            listOf("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR", "GIT_OBJECT_DIRECTORY", "GIT_PREFIX",
                "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_LITERAL_PATHSPECS", "GIT_GLOB_PATHSPECS", "GIT_NOGLOB_PATHSPECS",
                "GIT_ICASE_PATHSPECS").forEach { remove(it) }
            put("GIT_TERMINAL_PROMPT", "0")
            put("GIT_NO_LAZY_FETCH", "1")
            put("LC_ALL", "C")
            if (!write) put("GIT_OPTIONAL_LOCKS", "0")
        }
        val process = try {
            builder.start()
        } catch (e: IOException) {
            throw IllegalStateException("无法启动 Git，请检查安装位置与工作区目录。", e)
        }
        try {
            val stdout = collect(process.inputStream, limit)
            val stderr = collect(process.errorStream, 8192)
            process.outputStream.use { if (input != null) it.write(input.toByteArray(Charsets.UTF_8)) }
            check(process.waitFor(if (write) 90 else 25, TimeUnit.SECONDS)) {
                "Git 命令超时，请刷新核对仓库状态和提交记录后再操作。"
            }
            val result = stdout.get(5, TimeUnit.SECONDS)
            val errorOutput = stderr.get(5, TimeUnit.SECONDS)
            if (process.exitValue() != 0 && !(allowDifference && process.exitValue() == 1)) {
                val detail = errorOutput.text.trim().ifEmpty { result.text.trim() }.take(700)
                error(when {
                    "not a git repository" in detail || "must be run in a work tree" in detail -> "当前项目不在 Git 工作区中。请选择已有 Git 仓库。"
                    "dubious ownership" in detail -> "Git 拒绝访问这个仓库。请先核对目录所有者和信任设置。"
                    "Author identity unknown" in detail || "unable to auto-detect email" in detail -> "请先在仓库中配置 Git 用户名和邮箱，再提交。"
                    "index.lock" in detail -> "暂存区已被占用，请等待其他 Git 操作结束后再刷新。"
                    else -> "Git " + args.first() + " 失败（" + process.exitValue() + "）\n" + detail
                })
            }
            return result
        } finally {
            if (process.isAlive) {
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
            }
        }
    }

    companion object {
        private const val REFRESH = "仓库、暂存区或文件已变化，请刷新并重新审阅。"
        private val writeLock = Any()

        private fun findGit(): File? {
            val windows = File.separatorChar == '\\'
            val executable = if (windows) "git.exe" else "git"
            val candidates = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
                .map { File(it.trim('"')) }.filter { it.isAbsolute }.map { File(it, executable) }.toMutableList()
            if (windows) {
                System.getenv("ProgramFiles")?.let { candidates.add(File(it, "Git/cmd/git.exe")) }
                System.getenv("LOCALAPPDATA")?.let { candidates.add(File(it, "Programs/Git/cmd/git.exe")) }
            }
            return candidates.firstOrNull { it.isFile }
        }
    }
}
