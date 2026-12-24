package com.abzmdbzb.chat.ui

import androidx.compose.runtime.Composable

/** 系统返回键拦截（Android 生效；桌面空实现）。 */
@Composable
expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)