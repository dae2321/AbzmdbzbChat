package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.model.PirtenSession
import com.abzmdbzb.chat.model.UsageInfo

internal interface PirtenBackend {
    companion object {
        const val MODEL = "gpt-6.3-astra"
        const val URL = "https://api.pirten.com/v1"
        val secret = Regex("""sk-[A-Za-z0-9_-]{20,}|-----BEGIN [A-Z ]*PRIVATE KEY-----""")
    }

    suspend fun prepare(directory: String)

    suspend fun run(
        localId: String, session: PirtenSession, key: String, text: String, readOnly: Boolean,
        persist: (PirtenSession) -> Unit,
        render: (String, String, UsageInfo?) -> Unit,
        approve: suspend (String, String) -> Boolean,
    )
}
