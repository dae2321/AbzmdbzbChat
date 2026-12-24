package com.abzmdbzb.chat.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import com.abzmdbzb.chat.AndroidPlatform

actual fun copyText(text: String) {
    val cm = AndroidPlatform.context().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("abzmdbzb", text))
}

actual fun readClipboardAttachments(): List<PastedAttachment> = emptyList()

actual fun decodeImageBase64(base64: String): ImageBitmap? = null