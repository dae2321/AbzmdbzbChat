package com.abzmdbzb.chat.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.abzmdbzb.chat.AndroidPlatform

actual fun copyText(text: String) {
    val cm = AndroidPlatform.context().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("abzmdbzb", text))
}