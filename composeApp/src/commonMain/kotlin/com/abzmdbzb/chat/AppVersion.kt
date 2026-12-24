package com.abzmdbzb.chat

/** 客户端版本信息：与 composeApp/build.gradle.kts 中的 versionName / versionCode 保持一致。 */
const val APP_VERSION_NAME: String = "1.5.0"
const val APP_VERSION_CODE: Int = 19

/** 客户端更新仓库与插件市场仓库。 */
const val APP_GITHUB_REPO: String = "dae2321/AbzmdbzbChat"
const val PLUGIN_MARKET_REPO: String = "dae2321/AbzmdbzbPluginMarket"
const val DEFAULT_PLUGIN_MARKET_URL: String =
    "https://raw.githubusercontent.com/$PLUGIN_MARKET_REPO/main/index.json"

/** 比较两个语义化版本号：a > b 返回正数，a < b 返回负数，相等返回 0。 */
fun compareAppVersions(a: String, b: String): Int {
    fun parts(v: String): List<Int> = v.trim().removePrefix("v").removePrefix("V")
        .substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
    val pa = parts(a)
    val pb = parts(b)
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val x = pa.getOrElse(i) { 0 }
        val y = pb.getOrElse(i) { 0 }
        if (x != y) return x.compareTo(y)
    }
    return 0
}
