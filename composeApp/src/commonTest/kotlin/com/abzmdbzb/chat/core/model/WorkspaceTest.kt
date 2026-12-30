package com.abzmdbzb.chat.core.model

import com.abzmdbzb.chat.model.Conversation
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WorkspaceTest {
    @Test
    fun workspaceNameFromPathUsesLastSegment() {
        assertEquals("AiWork", workspaceNameFromPath("E:\\User\\AiWork"))
        assertEquals("AiWork", workspaceNameFromPath("E:\\User\\AiWork\\"))
        assertEquals("project", workspaceNameFromPath("/home/user/project"))
        assertEquals("工作区", workspaceNameFromPath("   "))
    }

    @Test
    fun ensureWorkspacesMigratesLegacyWorkspaceDirIntoDefaultWorkspace() {
        val legacy = AppSettings(workspaceDir = "E:\\User\\MyProject")
        val settings = ensureWorkspaces(legacy, "D:\\DefaultDir")
        assertEquals(1, settings.workspaces.size)
        val ws = settings.workspaces.single()
        assertEquals(DEFAULT_WORKSPACE_ID, ws.id)
        assertEquals(DEFAULT_WORKSPACE_NAME, ws.name)
        assertEquals("E:\\User\\MyProject", ws.path)
        assertEquals(DEFAULT_WORKSPACE_ID, settings.activeWorkspaceId)
        assertEquals("E:\\User\\MyProject", settings.workspaceDir)
    }

    @Test
    fun ensureWorkspacesFallsBackToDefaultDirWhenLegacyBlank() {
        val settings = ensureWorkspaces(AppSettings(), "D:\\DefaultDir")
        val ws = settings.workspaces.single()
        assertEquals("D:\\DefaultDir", ws.path)
        assertEquals("D:\\DefaultDir", settings.workspaceDir)
    }

    @Test
    fun ensureWorkspacesKeepsActiveCustomWorkspaceAndSyncsWorkspaceDir() {
        val custom = WorkspaceConfig(id = "ws-1", name = "Demo", path = "E:\\Demo")
        val legacy = AppSettings(
            workspaces = listOf(custom),
            activeWorkspaceId = "ws-1",
            workspaceDir = "E:\\Stale",
        )
        val settings = ensureWorkspaces(legacy, "D:\\DefaultDir")
        assertEquals(2, settings.workspaces.size)
        assertEquals(DEFAULT_WORKSPACE_ID, settings.workspaces.first().id)
        assertEquals("D:\\DefaultDir", settings.workspaces.first().path)
        assertEquals("ws-1", settings.activeWorkspaceId)
        assertEquals("E:\\Demo", settings.workspaceDir)
    }

    @Test
    fun ensureWorkspacesRepairsInvalidActiveIdAndBlankFields() {
        val broken = WorkspaceConfig(id = "ws-2", name = " ", path = " ")
        val legacy = AppSettings(
            workspaces = listOf(broken),
            activeWorkspaceId = "missing",
            workspaceDir = "E:\\Ignored",
        )
        val settings = ensureWorkspaces(legacy, "D:\\DefaultDir")
        val repaired = settings.workspaces.first { it.id == "ws-2" }
        assertEquals("D:\\DefaultDir", repaired.path)
        assertEquals("DefaultDir", repaired.name)
        assertEquals(DEFAULT_WORKSPACE_ID, settings.activeWorkspaceId)
        assertEquals("D:\\DefaultDir", settings.workspaceDir)
        assertTrue(settings.workspaces.any { it.id == DEFAULT_WORKSPACE_ID })
    }

    @Test
    fun ensureWorkspacesIsIdempotent() {
        val once = ensureWorkspaces(AppSettings(workspaceDir = "E:\\A"), "D:\\DefaultDir")
        val twice = ensureWorkspaces(once, "D:\\DefaultDir")
        assertEquals(once, twice)
    }

    @Test
    fun migrateLegacyDefaultWorkspaceOnlyRewritesDefaultDirectory() {
        val legacyHome = "C:\\Users\\Demo"
        val newDefault = "D:\\YunRuan\\data\\workspace"
        val custom = WorkspaceConfig(id = "ws-1", name = "AiWork", path = "E:\\User\\AiWork")
        val settings = AppSettings(
            workspaces = listOf(
                WorkspaceConfig(id = DEFAULT_WORKSPACE_ID, name = DEFAULT_WORKSPACE_NAME, path = legacyHome),
                custom,
            ),
            activeWorkspaceId = "ws-1",
            workspaceDir = "E:\\User\\AiWork",
        )
        val migrated = settings.migrateLegacyDefaultWorkspace(legacyHome, newDefault)
        assertEquals(newDefault, migrated.workspaces.first { it.id == DEFAULT_WORKSPACE_ID }.path)
        assertEquals("E:\\User\\AiWork", migrated.workspaces.first { it.id == "ws-1" }.path)
        assertEquals("E:\\User\\AiWork", migrated.workspaceDir)

        val activeDefault = AppSettings(
            workspaces = listOf(WorkspaceConfig(id = DEFAULT_WORKSPACE_ID, name = DEFAULT_WORKSPACE_NAME, path = legacyHome)),
            activeWorkspaceId = DEFAULT_WORKSPACE_ID,
            workspaceDir = legacyHome,
        ).migrateLegacyDefaultWorkspace(legacyHome, newDefault)
        assertEquals(newDefault, activeDefault.workspaceDir)
    }

    @Test
    fun legacyConversationJsonDefaultsToDefaultWorkspace() {
        val json = Json { ignoreUnknownKeys = true }
        val legacy = """{"id":"c1","title":"旧会话","messages":[],"createdAt":1,"updatedAt":2,"model":"m"}"""
        val decoded = json.decodeFromString<Conversation>(legacy)
        assertEquals("", decoded.workspaceId)
        val grouped = Conversation(id = "c2", workspaceId = "ws-1")
        val roundTrip = json.decodeFromString<Conversation>(json.encodeToString(Conversation.serializer(), grouped))
        assertEquals("ws-1", roundTrip.workspaceId)
    }
}