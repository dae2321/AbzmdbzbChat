package com.abzmdbzb.chat.core.git

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GitWorkspaceTest {
    private class Repo(val root: File) {
        val workspace = GitWorkspace(root)

        fun git(vararg args: String, expected: Int = 0): String {
            val builder = ProcessBuilder("git", *args).directory(root).redirectErrorStream(true)
            with(builder.environment()) {
                keys.filter { it.startsWith("GIT_") }.forEach { remove(it) }
                put("GIT_CONFIG_GLOBAL", File(root.parentFile, "isolated-config").path)
                put("GIT_CONFIG_NOSYSTEM", "1")
                put("GIT_TERMINAL_PROMPT", "0")
            }
            val proc = builder.start()
            proc.outputStream.close()
            val out = proc.inputStream.bufferedReader().readText()
            assertEquals(expected, proc.waitFor(), out)
            return out.trimEnd()
        }

        fun write(path: String, text: String) = File(root, path).apply {
            parentFile.mkdirs()
            writeText(text)
        }

        fun seed(path: String = "tracked.txt", text: String = "base\n") {
            write(path, text)
            git("add", "--", path)
            git("commit", "--quiet", "-m", "base")
        }

        fun change(path: String, area: GitArea) {
            val state = workspace.status()
            val entry = state.items.single { it.path == path && it.area == area }
            workspace.toggle(state, workspace.preview(state, entry))
        }
    }

    private fun repository(test: Repo.() -> Unit) {
        val parent = Files.createTempDirectory("yunrun-git-").toFile().canonicalFile
        try {
            val root = File(parent, "审阅 & sample").apply { mkdir() }
            Repo(root).apply {
                git("init", "--quiet", "--initial-branch=main", "--template=")
                assertEquals(root.canonicalFile, File(git("rev-parse", "--show-toplevel")).canonicalFile)
                git("config", "user.name", "Local Test")
                git("config", "user.email", "test@example.invalid")
                git("config", "commit.gpgSign", "false")
                git("config", "core.autocrlf", "false")
                git("config", "core.hooksPath", File(root, ".git/hooks").path)
                test()
            }
        } finally {
            check(parent.parentFile == File(System.getProperty("java.io.tmpdir")).canonicalFile && parent.name.startsWith("yunrun-git-"))
            parent.deleteRecursively()
        }
    }

    @Test
    fun startsFromSubdirectoryAndShowsAllFilesIncludingUntracked() = repository {
        seed()
        val child = File(root, "nested").apply { mkdir() }
        write("tracked.txt", "edited outside\n")
        write("nested/中文 file.kt", "class Main\n")
        write(".git/info/exclude", "ignored.log\n")
        write("ignored.log", "not reported")
        val nested = GitWorkspace(child)
        val tree = nested.worktrees().single()
        assertEquals(root.canonicalFile, File(tree.first).canonicalFile)
        assertEquals("main", tree.second.substringBefore(" · "))
        val state = nested.status()
        assertEquals(root.canonicalFile, state.root)
        assertEquals("main", state.branch)
        assertEquals(setOf("tracked.txt", "nested/中文 file.kt"), state.items.map { it.path }.toSet())
        val added = state.items.single { it.code == "?" }
        assertTrue(nested.preview(state, added).text.contains("+class Main"))
        val edited = state.items.single { it.code == "M" }
        val diff = nested.preview(state, edited).text
        assertTrue("-base" in diff && "+edited outside" in diff)
        assertTrue(state.staged.isEmpty())
        assertEquals("", git("diff", "--cached", "--name-only"))
    }

    @Test
    fun stagesOnlyLiteralPathAndUnstagesWithoutChangingAnUnbornWorktree() = repository {
        val path = "-[a] 空格 & whoami.txt"
        val keep = write(path, "literal\n")
        write("-a 空格 & whoami.txt", "other\n")
        assertEquals(null, workspace.status().head)
        change(path, GitArea.WORKTREE)
        assertEquals(listOf(path), workspace.status().staged.map { it.path })
        change(path, GitArea.INDEX)
        assertEquals("literal\n", keep.readText())
        assertTrue(workspace.status().staged.isEmpty())
        assertEquals(2, workspace.status().items.size)
    }

    @Test
    fun initialCommitUsesOnlyTheIndexWithUtf8Message() = repository {
        write("新文件.txt", "hello\n")
        write("keep.txt", "keep\n")
        change("新文件.txt", GitArea.WORKTREE)
        val message = "初始版本 & 手动确认\n\n保留正文 (A | B) 和 %PATH%"
        val id = workspace.commit(workspace.status(), message)
        assertTrue(id.length >= 7 && git("rev-parse", "HEAD").startsWith(id))
        assertEquals(message, git("log", "-1", "--format=%B"))
        assertEquals("hello", git("show", "HEAD:新文件.txt"))
        assertEquals("keep.txt", workspace.status().items.single().path)
    }

    @Test
    fun stagedAndUnstagedPartsOfOneFileAreDifferentAndCommitLeavesLocalEdits() = repository {
        seed()
        val file = write("tracked.txt", "first\n")
        change("tracked.txt", GitArea.WORKTREE)
        file.writeText("second\n")
        val state = workspace.status()
        assertEquals(2, state.items.size)
        val staged = workspace.preview(state, state.staged.single()).text
        val pending = workspace.preview(state, state.items.single { it.area == GitArea.WORKTREE }).text
        assertTrue("-base" in staged && "+first" in staged && "second" !in staged)
        assertTrue("-first" in pending && "+second" in pending)
        workspace.commit(state, "only stage one")
        assertEquals("first", git("show", "HEAD:tracked.txt"))
        assertEquals("second\n", file.readText())
        assertEquals(GitArea.WORKTREE, workspace.status().items.single().area)
    }

    @Test
    fun unstageRestoresIndexButKeepsLaterEdits() = repository {
        seed()
        val file = write("tracked.txt", "first\n")
        change("tracked.txt", GitArea.WORKTREE)
        file.writeText("later\n")
        change("tracked.txt", GitArea.INDEX)
        assertEquals("", git("diff", "--cached", "--name-only"))
        assertEquals("later\n", file.readText())
    }

    @Test
    fun stalePreviewCannotStageNewWorkOrUnstageAnotherVersion() = repository {
        seed()
        val file = write("tracked.txt", "before\n")
        val state = workspace.status()
        val patch = workspace.preview(state, state.items.single())
        file.writeText("after!\n")
        assertFailsWith<IllegalStateException> { workspace.toggle(state, patch) }
        assertEquals("", git("diff", "--cached", "--name-only"))
        change("tracked.txt", GitArea.WORKTREE)
        val second = workspace.status()
        val old = workspace.preview(second, second.staged.single())
        file.writeText("third\n")
        git("add", "tracked.txt")
        assertFailsWith<IllegalStateException> { workspace.toggle(second, old) }
        assertEquals("third", git("show", ":tracked.txt"))
    }

    @Test
    fun confirmationRequiresTheSameStagedContentBranchAndRepository() = repository {
        seed()
        val file = write("tracked.txt", "first\n")
        change("tracked.txt", GitArea.WORKTREE)
        val before = workspace.status()
        file.writeText("second\n")
        git("add", "tracked.txt")
        assertFailsWith<IllegalStateException> { workspace.commit(before, "changed staged blob") }
        val current = workspace.status()
        git("switch", "-q", "-c", "other")
        assertFailsWith<IllegalStateException> { workspace.commit(current, "wrong branch") }
        val currentBranch = workspace.status()
        repository {
            write("other.txt", "no\n")
            change("other.txt", GitArea.WORKTREE)
            assertFailsWith<IllegalStateException> { workspace.commit(currentBranch, "wrong repo") }
            assertEquals(null, workspace.status().head)
        }
        assertEquals("base", git("log", "-1", "--format=%s"))
        assertEquals("second", git("show", ":tracked.txt"))
    }

    @Test
    fun handlesRenamesAndDeletedFilesWithoutRestoringWorkingCopies() = repository {
        seed("old.txt")
        git("mv", "old.txt", "moved 中文.txt")
        val renamed = workspace.status()
        assertEquals("old.txt", renamed.staged.single().previousPath)
        assertTrue("rename" in workspace.preview(renamed, renamed.staged.single()).text)
        change("moved 中文.txt", GitArea.INDEX)
        val changed = workspace.status()
        assertTrue(changed.staged.isEmpty())
        val deleted = changed.items.single { it.code == "D" }
        assertEquals("old.txt", deleted.path)
        assertTrue("-base" in workspace.preview(changed, deleted).text)
        change("old.txt", GitArea.WORKTREE)
        assertEquals("D", workspace.status().staged.single().code)
        change("old.txt", GitArea.INDEX)
        assertFalse(File(root, "old.txt").exists())
        assertEquals("base\n", File(root, "moved 中文.txt").readText())
    }

    @Test
    fun reportsBinaryAndOversizedDiffsWithoutPretendingTheyAreEmpty() = repository {
        File(root, "blob.bin").writeBytes(byteArrayOf(0, 1, 3, 0, -1))
        val file = write("large.txt", "lots of lines and numbers\n".repeat(50_000))
        val state = workspace.status()
        val binary = workspace.preview(state, state.items.single { it.path == "blob.bin" })
        assertTrue(binary.binary)
        val large = workspace.preview(state, state.items.single { it.path == "large.txt" })
        assertTrue(large.truncated)
        assertTrue(large.text.length < 400_000)
        file.appendText("last\n")
        assertFailsWith<IllegalStateException> { workspace.toggle(state, large) }
        assertTrue(workspace.status().staged.isEmpty())
    }

    @Test
    fun blockedAndRejectedCommitsNeverRunSilently() = repository {
        seed()
        assertFailsWith<IllegalStateException> { workspace.commit(workspace.status(), "empty") }
        write("next.txt", "next\n")
        change("next.txt", GitArea.WORKTREE)
        val snapshot = workspace.status()
        assertFailsWith<IllegalStateException> { workspace.commit(snapshot, "  \n ") }
        write(".git/hooks/pre-commit", "#!/bin/sh\necho review-needed >&2\nexit 1\n").apply { setExecutable(true) }
        val failed = assertFailsWith<IllegalStateException> { workspace.commit(snapshot, "blocked") }
        assertTrue(failed.message.orEmpty().contains("review-needed"), failed.message)
        assertEquals("base", git("log", "-1", "--format=%s"))
        assertEquals(snapshot.staged, workspace.status().staged)
    }

    @Test
    fun conflictsAreVisibleAndDoNotAccidentallyBecomeResolved() = repository {
        seed()
        git("switch", "-q", "-c", "side")
        seed("tracked.txt", "side\n")
        git("switch", "-q", "main")
        seed("tracked.txt", "main\n")
        git("merge", "-q", "side", expected = 1)
        val state = workspace.status()
        val conflict = state.items.single { it.area == GitArea.CONFLICT }
        val patch = workspace.preview(state, conflict)
        assertTrue(state.commitBlocked != null)
        assertFailsWith<IllegalStateException> { workspace.toggle(state, patch) }
        assertFailsWith<IllegalStateException> { workspace.commit(state, "unsafe") }
        assertTrue(git("ls-files", "-u").isNotBlank())
    }

    @Test
    fun detectsMissingWorkspaceUninitializedDirectoryAndMissingExecutable() = repository {
        assertFailsWith<IllegalStateException> { GitWorkspace(File(root, "missing")).status() }
        assertFailsWith<IllegalStateException> { GitWorkspace(root.parentFile).status() }
        assertFailsWith<IllegalStateException> { GitWorkspace(root, File(root, "missing-git.exe")).status() }
    }

    @Test
    fun diffRowsKeepOldAndNewCoordinatesAcrossHunksAndHeaderLikeSource() {
        val rows = com.abzmdbzb.chat.ui.GitLines(
            "diff --git a/test b/test\n--- a/test\n+++ b/test\n@@ -4,2 +4,2 @@ f\n same\n--- removed\n+++ inserted\n" +
                "\\ No newline at end of file\n@@ -22,0 +23 @@\n+next\n"
        )
        assertEquals(2, rows.added)
        assertEquals(1, rows.removed)
        assertEquals(4, rows.lines.first { it.text == "same" }.old)
        assertEquals(5, rows.lines.first { it.text == "-- removed" }.old)
        assertEquals(5, rows.lines.first { it.text == "++ inserted" }.new)
        assertEquals(23, rows.lines.last { it.text == "next" }.new)
        assertTrue(com.abzmdbzb.chat.ui.GitLines("@@ -1 +1 @@\n+" + "1".repeat(30000)).clipped)
    }

    @Test
    fun replacingAFileWithADirectoryCannotRecursivelyStageNewChildren() = repository {
        seed()
        assertTrue(File(root, "tracked.txt").delete())
        write("tracked.txt/nested.txt", "separate\n")
        val state = workspace.status()
        val deleted = state.items.single { it.code == "D" }
        val patch = workspace.preview(state, deleted)
        assertTrue(patch.blocked != null)
        assertFailsWith<IllegalStateException> { workspace.toggle(state, patch) }
        assertEquals("", git("diff", "--cached", "--name-only"))
        assertEquals("separate\n", File(root, "tracked.txt/nested.txt").readText())
    }

    @Test
    fun reviewDoesNotAlterIndexAndConfirmationRejectsAnExtraStagedFile() = repository {
        seed()
        write("tracked.txt", "already staged\n")
        git("add", "tracked.txt")
        write("tracked.txt", "still editing\n")
        write("other.txt", "another change\n")
        val index = File(root, ".git/index")
        val before = index.readBytes()
        val state = workspace.status()
        state.items.forEach { workspace.preview(state, it) }
        assertTrue(before.contentEquals(index.readBytes()))
        change("other.txt", GitArea.WORKTREE)
        assertFailsWith<IllegalStateException> { workspace.commit(state, "do not include another file") }
        assertEquals("base", git("log", "-1", "--format=%s"))
        change("other.txt", GitArea.INDEX)
        assertEquals(state.staged, workspace.status().staged)
        assertEquals("already staged", git("show", ":tracked.txt"))
        assertEquals("still editing\n", File(root, "tracked.txt").readText())
    }

    @Test
    fun nestedRepositoryIsNotStagedAsAnOrdinaryDirectory() = repository {
        seed()
        val nested = File(root, "nested").apply { mkdir() }
        git("-C", nested.path, "init", "--quiet", "--initial-branch=main", "--template=")
        write("nested/inner.txt", "separate work\n")
        val state = workspace.status()
        val item = state.items.single()
        assertTrue(item.submodule)
        val preview = workspace.preview(state, item)
        assertTrue(preview.blocked != null)
        assertFailsWith<IllegalStateException> { workspace.toggle(state, preview) }
        assertTrue(workspace.status().staged.isEmpty())
        assertEquals("inner.txt", GitWorkspace(nested).status().items.single().path)
    }

    @Test
    fun supportsWorktreeGitFilesAndDistinguishesDetachedHead() = repository {
        seed()
        val tree = File(root.parentFile, "second tree")
        git("worktree", "add", "--quiet", "--detach", tree.path)
        val linked = GitWorkspace(tree)
        val state = linked.status()
        assertTrue(state.detached && state.branchLabel.contains("HEAD"))
        assertEquals(tree.canonicalFile, state.root)
        File(tree, "tracked.txt").writeText("in separate tree\n")
        val next = linked.status()
        linked.toggle(next, linked.preview(next, next.items.single()))
        assertTrue(linked.status().staged.isNotEmpty())
        assertTrue(workspace.status().items.isEmpty())
    }
}
