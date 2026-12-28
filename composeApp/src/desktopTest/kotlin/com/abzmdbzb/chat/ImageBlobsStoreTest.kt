package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.core.store.ImageBlobs
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.model.ChatAttachment
import com.abzmdbzb.chat.model.ChatMedia
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.ConversationStoreData
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.ui.decodeImageThumb
import java.io.File
import java.nio.file.Files
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class ImageBlobsStoreTest {
    private val dir: String = Files.createTempDirectory("img-blobs-test").toAbsolutePath().toString()

    @AfterTest
    fun cleanup() {
        check(dir.contains("img-blobs-test")) { "refuse to clean non-temp dir: $dir" }
        File(dir).deleteRecursively()
    }

    @Test
    fun largeImageIsExternalizedToBlobFileAndDiskJsonShrinksDramatically() {
        // 生成约 2MB 有效 base64 字符串
        val raw = ByteArray(1_500_000) { (it % 251).toByte() }
        val b64 = Base64.encode(raw)
        assertTrue(b64.length > ImageBlobs.MIN_EXTERNALIZE_CHARS)
        val msg = ChatMessage(
            role = Role.ASSISTANT,
            content = "图来了",
            media = listOf(ChatMedia(kind = "image", base64 = b64, mime = "image/png")),
            attachments = listOf(ChatAttachment(name = "a.png", mime = "image/png", kind = "image", imageBase64 = b64)),
        )
        val data = ConversationStoreData(listOf(Conversation(id = "c1", title = "t", messages = listOf(msg))), "c1", version = 2)
        val store = ConversationStore(dir)
        store.load()
        store.save(data).getOrThrow()

        val diskText = File(dir, "conversations.v2.json").readText()
        assertTrue(diskText.length < 20_000, "disk JSON must not embed multi-MB base64, got ${diskText.length} chars")
        assertTrue(diskText.contains(ImageBlobs.BLOB_PREFIX), diskText)

        val reloaded = store.load()
        val ref = reloaded.conversations.single().messages.single().media.single().base64
        assertTrue(ref.startsWith(ImageBlobs.BLOB_PREFIX))
        assertTrue(raw.contentEquals(ImageBlobs.resolveBytes(ref)))
        val hydrated = ImageBlobs.hydrate(reloaded.conversations.single().messages).single()
        assertEquals(b64, hydrated.media.single().base64)
        assertEquals(b64, hydrated.attachments.single().imageBase64)
    }

    @Test
    fun testDataDirectoryIsNotUserHomeDirectory() {
        val homeData = File(System.getProperty("user.home"), ".abzmdbzb-chat").absolutePath
        check(dir != homeData) { "test dir must not be user home data dir" }
        assertTrue(System.getProperty("abzmdbzb.dataDir").orEmpty().contains("app-data"), "abzmdbzb.dataDir must be isolated")
    }

    @Test
    fun videoAndAudioUseLocalBlobs() {
        val bytes = ByteArray(300000) { it.toByte() }
        val b64 = Base64.encode(bytes)
        val turn = ChatMessage(role = Role.USER, content = "test", attachments = listOf(
            ChatAttachment("clip.mp4", mime = "video/mp4", kind = "video", videoBase64 = b64),
            ChatAttachment("clip.wav", mime = "audio/wav", kind = "audio", audioBase64 = b64)))
        val stored = ImageBlobs.externalize(listOf(turn), dir).single().attachments
        for (ref in listOf(stored.first().videoBase64, stored.last().audioBase64)) {
            assertTrue(ImageBlobs.isRef(ref))
            assertTrue(bytes.contentEquals(ImageBlobs.resolveBytes(ref, dir)))
        }
    }

    @Test
    fun tinyImagesAreKeptInlineSoExistingContractsStayUnchanged() {
        val tiny = "aGVsbG8=" // "hello"
        val msgs = listOf(ChatMessage(role = Role.USER, content = "hi", attachments = listOf(
            ChatAttachment(name = "a.png", kind = "image", imageBase64 = tiny)
        )))
        val out = ImageBlobs.externalize(msgs)
        assertEquals(tiny, out.single().attachments.single().imageBase64)
        assertEquals(tiny, ImageBlobs.toBase64(tiny))
    }

    @Test
    fun thumbnailDecoderDownscalesLargeBitmapWithoutAllocatingFullSize() {
        // 画一张 3000x2000 的纯色 PNG（字节本身很小，但全尺寸 ARGB 位图是 24MB）
        val bmp = java.awt.image.BufferedImage(3000, 2000, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = bmp.createGraphics()
        g.color = java.awt.Color(40, 160, 200)
        g.fillRect(0, 0, 3000, 2000)
        g.dispose()
        val bytes = java.io.ByteArrayOutputStream().use { out ->
            javax.imageio.ImageIO.write(bmp, "png", out)
            out.toByteArray()
        }
        val thumb = decodeImageThumb(bytes, 600)
        assertNotNull(thumb)
        assertTrue(maxOf(thumb.width, thumb.height) <= 600, "decoded thumb ${thumb.width}x${thumb.height} exceeds 600px cap")
    }
}
