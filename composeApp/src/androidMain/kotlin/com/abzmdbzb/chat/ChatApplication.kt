package com.abzmdbzb.chat

import android.app.Application
import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class ChatApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AndroidPlatform.init(this)
        runCatching { PDFBoxResourceLoader.init(this) }
    }
}

object AndroidPlatform {
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun context(): Context = appContext ?: error("AndroidPlatform 未初始化")

    fun filesDir(): String = context().filesDir.absolutePath
}
