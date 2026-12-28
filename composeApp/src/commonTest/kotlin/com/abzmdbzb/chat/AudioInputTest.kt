package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.protocol.ProtocolTranslator
import com.abzmdbzb.chat.model.ChatAttachment
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import kotlin.test.Test
import kotlin.test.assertTrue

class AudioInputTest {
    @Test
    fun openAiRequestCarriesNativeInputAudioAndImages() {
        val req = ProtocolTranslator.buildChatRequest(
            ProviderConfig(id = "p", protocol = ProtocolType.OPENAI, baseUrl = "https://integrate.api.nvidia.com/v1"),
            KeyConfig(id = "k", apiKey = "sk-test"),
            "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning",
            listOf(
                ChatMessage(
                    role = Role.USER,
                    content = "听听这段音频",
                    attachments = listOf(
                        ChatAttachment(name = "voice.wav", mime = "audio/wav", kind = "audio", audioBase64 = "UklGRg=="),
                        ChatAttachment(name = "pic.png", mime = "image/png", kind = "image", imageBase64 = "iVBORw0="),
                    ),
                )
            ),
        )
        assertTrue(req.body.contains("\"type\":\"input_audio\""), req.body)
        assertTrue(req.body.contains("\"format\":\"wav\""), req.body)
        assertTrue(req.body.contains("\"data\":\"UklGRg==\""), req.body)
        assertTrue(req.body.contains("\"type\":\"image_url\""), req.body)
    }
}
