package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.app.SingleInstance
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SingleInstanceTest {
    @Test
    fun secondLaunchActivatesFirstAndExits() {
        val dir = Files.createTempDirectory("single-instance-test").toFile()
        val lockFile = File(dir, "client-ui.lock")
        val activated = CountDownLatch(1)
        val first = SingleInstance.acquire(lockFile) { activated.countDown() }
        assertNotNull(first)
        try {
            val second = SingleInstance.acquire(lockFile) { }
            assertNull(second)
            assertTrue(activated.await(3, TimeUnit.SECONDS), "重复启动应唤醒已运行实例")
        } finally {
            first.close()
            val third = SingleInstance.acquire(lockFile) { }
            assertNotNull(third, "关闭后应释放单实例锁")
            third.close()
            dir.deleteRecursively()
        }
    }
}