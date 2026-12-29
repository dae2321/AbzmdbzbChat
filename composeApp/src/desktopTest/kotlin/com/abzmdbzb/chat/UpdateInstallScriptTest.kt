package com.abzmdbzb.chat

import kotlin.test.Test
import kotlin.test.assertTrue

class UpdateInstallScriptTest {
    @Test
    fun windowsUpdateScriptWaitsForExitThenInstallsAndRelaunches() {
        val method = Class.forName("com.abzmdbzb.chat.core.store.Platform_desktopKt")
            .getDeclaredMethod(
                "windowsUpdateScript",
                String::class.java, String::class.java, String::class.java,
                String::class.java, String::class.java, String::class.java,
            )
        method.isAccessible = true
        val setup = method.invoke(
            null, "1234", "C:\\Users\\a b\\updates\\YunRuan-setup.exe",
            "C:\\Users\\a b\\App", "C:\\Temp\\u1", "YunRuan.exe", "exe",
        ) as String
        assertTrue(setup.contains("chcp 65001 >nul"), setup)
        assertTrue(setup.contains("set \"APPPID=1234\""), setup)
        assertTrue(setup.contains("tasklist /FI \"PID eq %APPPID%\""), setup)
        assertTrue(setup.contains("start \"\" /wait \"%TARGET%\" /S"), setup)
        assertTrue(setup.contains("start \"\" \"%APPDIR%\\%EXE%\""), setup)

        val zip = method.invoke(
            null, "1", "C:\\updates\\YunRuan-windows-x64.zip",
            "C:\\App", "C:\\Temp\\u2", "YunRuan.exe", "zip",
        ) as String
        assertTrue(zip.contains("Expand-Archive"), zip)
        assertTrue(zip.contains("xcopy /E /I /Y /Q \"%WORKDIR%\\YunRuan\\*\" \"%APPDIR%\\\""), zip)
    }
}
