package com.abzmdbzb.chat.core.skill

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkillCatalogTest {
    private lateinit var root: File

    @BeforeTest
    fun setup() {
        root = Files.createTempDirectory("abz_skills").toFile()
    }

    @AfterTest
    fun teardown() {
        root.deleteRecursively()
    }

    @Test
    fun parsesFrontmatterNameAndDescription() {
        val skill = SkillCatalog.parseSkillText(
            "---\nname: \"code-review\"\ndescription: '审查代码改动并指出风险'\n---\n\n# 标题\n正文",
            "C:/skills/code-review/SKILL.md", "C:/skills/code-review", "code-review", "C:/skills",
        )
        assertNotNull(skill)
        assertEquals("code-review", skill.name)
        assertEquals("审查代码改动并指出风险", skill.description)
    }

    @Test
    fun parsesFoldedBlockDescription() {
        val skill = SkillCatalog.parseSkillText(
            "---\nname: deploy\ndescription: >\n  部署到服务器\n  并检查健康状态\n---\n",
            "/s/deploy/SKILL.md", "/s/deploy", "deploy", "/s",
        )
        assertNotNull(skill)
        assertEquals("deploy", skill.name)
        assertEquals("部署到服务器 并检查健康状态", skill.description)
    }

    @Test
    fun infersNameFromHeadingAndDescriptionFromFirstParagraph() {
        val skill = SkillCatalog.parseSkillText(
            "# 周报助手\n\n把本周工作整理成周报。\n第二行说明。\n",
            "/s/weekly/SKILL.md", "/s/weekly", "weekly-folder", "/s",
        )
        assertNotNull(skill)
        assertEquals("周报助手", skill.name)
        assertEquals("把本周工作整理成周报。", skill.description)
    }

    @Test
    fun fallsBackToFolderNameWithoutFrontmatterOrHeading() {
        val skill = SkillCatalog.parseSkillText(
            "直接写步骤。\n",
            "/s/my-tool/SKILL.md", "/s/my-tool", "my-tool", "/s",
        )
        assertNotNull(skill)
        assertEquals("my-tool", skill.name)
        assertEquals("直接写步骤。", skill.description)
    }

    @Test
    fun blankOrMissingNameReturnsNull() {
        assertNull(SkillCatalog.parseSkillText("   \n", "/s/x/SKILL.md", "/s/x", "", "/s"))
    }

    @Test
    fun discoversSkillsFromRootsAndResources() {
        val demo = File(root, "demo-skill").apply { mkdirs() }
        File(demo, "skill.md").writeText("---\nname: demo\ndescription: 演示技能\n---\n# Demo\n")
        File(demo, "scripts").mkdirs()
        File(demo, "scripts/run.txt").writeText("echo hi\n")
        File(root, "not-a-skill").mkdirs()
        File(root, "not-a-skill/readme.txt").writeText("x")
        File(root, ".hidden").apply { mkdirs() }
        File(root, ".hidden/SKILL.md").writeText("---\nname: hidden\n---\n")

        val skills = SkillCatalog.discoverRoots(listOf(root.absolutePath))
        assertEquals(listOf("demo"), skills.map { it.name })
        val skill = skills.first()
        assertEquals("演示技能", skill.description)
        assertEquals(root.absolutePath, skill.source)

        val files = SkillCatalog.resourceFiles(skill)
        assertTrue(files.any { it.contains("scripts/run.txt") }, files.toString())
        assertTrue(SkillCatalog.indexPrompt(skills).contains("demo：演示技能"))

        // 支持按目录名查找（extraDir 指向包含技能目录的根）
        assertNotNull(SkillCatalog.find("demo-skill", "", root.absolutePath))
        assertNull(SkillCatalog.find("missing", "", root.absolutePath))
    }

    @Test
    fun extraRootCanBeSingleSkillDirectory() {
        val single = File(root, "single").apply { mkdirs() }
        File(single, "SKILL.md").writeText("---\nname: solo\ndescription: 单目录技能\n---\n")
        val skills = SkillCatalog.discover(workspace = "", extraDir = single.absolutePath, includeGlobal = false)
        assertEquals(listOf("solo"), skills.map { it.name })
    }
}