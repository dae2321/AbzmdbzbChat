package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.media.MediaIntent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaIntentTest {
    @Test
    fun recognizesExplicitImageAndVideoRequests() {
        assertEquals("image", MediaIntent.detect("生成一张电影感画面：雨夜霓虹街道"))
        assertEquals("image", MediaIntent.detect("画一幅治愈系插画：窗边晒太阳的橘猫"))
        assertEquals("image", MediaIntent.detect("制作一张产品海报"))
        assertEquals("video", MediaIntent.detect("生成一段视频：海浪拍打礁石，镜头缓慢推进"))
        assertEquals("video", MediaIntent.detect("制作一个 5 秒短视频"))
    }

    @Test
    fun doesNotTriggerOnDiscussionOrCodeRequests() {
        assertNull(MediaIntent.detect("解释一下这张图片的内容"))
        assertNull(MediaIntent.detect("帮我写一段生成图片的代码"))
        assertNull(MediaIntent.detect("给我一份视频生成的提示词"))
        assertNull(MediaIntent.detect("列出工作区里的图片文件"))
        assertNull(MediaIntent.detect(""))
    }
}
