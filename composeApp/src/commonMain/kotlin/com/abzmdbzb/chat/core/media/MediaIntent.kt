package com.abzmdbzb.chat.core.media

/**
 * 一体化对话中的生成意图识别。
 * 只识别明确要求「生成 / 制作 / 画 / 创作」图片或视频的祈使句；
 * 讨论代码、提示词、教程或询问已有图片时不触发媒体生成。
 */
object MediaIntent {
    private val codeTerms = Regex(
        "(代码|函数|脚本|教程|怎么写|如何写|示例|提示词|prompt|regex|sql|源码|实现方案|写代码)",
        RegexOption.IGNORE_CASE,
    )
    private val videoVerb = Regex("(生成|制作|做|创建|来|拍|渲染|剪辑|产出)")
    private val videoNoun = Regex("(视频|短片|动画|片头|宣传片|mv)")
    private val imageVerb = Regex("(生成|制作|画|绘|创作|来|设计|产出)")
    private val imageNoun = Regex("(图片|图像|插画|海报|壁纸|头像|照片|封面|静物|画面|图)")

    fun detect(text: String): String? {
        val head = text.trim().take(80)
        if (head.isEmpty() || codeTerms.containsMatchIn(head)) return null
        if (videoVerb.find(head) != null && videoNoun.find(head) != null) return "video"
        if (imageVerb.find(head) != null && imageNoun.find(head) != null) return "image"
        return null
    }
}
