package com.tidedl.core.cookie

/**
 * Cookie 安全禁令（M0 风险 R2 的硬性红线，代码与流程都要遵守）。
 *
 * 本对象把禁令写成代码可引用的常量，供壳工程的 lint/审查对照，
 * 也供崩溃上报、日志、备份等模块在提交前自查。违反任意一条即视为
 * 安全事故：修掉之前不得发布。
 */
object CookieSecurityRules {

    /** 禁止明文存 Cookie：禁止常驻 `cacheDir/cookies.txt`，禁止明文字段进 Room/MMKV/备份。 */
    const val NO_PLAINTEXT_STORAGE: String =
        "Cookie 只以密文形式持久化；明文只存在于内存，且只在解密→导出→删除的短暂窗口内。"

    /** 禁止读 WebView 私有 SQLite：`app_webview/Default/Cookies` 是 WebView 私有实现细节。 */
    const val NO_WEBVIEW_PRIVATE_DB: String =
        "禁止打开 app_webview/Default/Cookies；导入 Cookie 只走 CookieManager 公开 API。"

    /** 禁止存账号密码：本模块只存登录后的 Cookie。 */
    const val NO_CREDENTIALS: String =
        "禁止存储用户名/密码；登录只发生在 WebView 内，TideDL 不触碰、不记录账号密码。"

    /** 禁止把 Cookie 写进日志/崩溃报告：值、密文、IV 一律不许打印。 */
    const val NO_COOKIE_IN_LOGS: String =
        "日志与崩溃报告只允许 CookieVault.safeDescription 的脱敏形式（站点 + 条数 + 档案 id）。"

    /** 临时 cookies.txt 用后必须删除：导出只在调用时临时生成，不得常驻。 */
    const val TEMP_FILE_MUST_BE_DELETED: String =
        "导出的临时 cookies.txt 须在 yt-dlp 进程结束后立即删除；失败时也要删（finally）。"

    /** 全部禁令（供审查清单逐项勾选）。 */
    val ALL: List<String> = listOf(
        NO_PLAINTEXT_STORAGE,
        NO_WEBVIEW_PRIVATE_DB,
        NO_CREDENTIALS,
        NO_COOKIE_IN_LOGS,
        TEMP_FILE_MUST_BE_DELETED,
    )

    /**
     * 脱敏自查：一段准备写进日志的文本，不得含有任何 Cookie 值或密文。
     * 调用方在写日志前，把可疑文本与已知敏感值列表（Cookie 值、密文 Base64）
     * 一起传进来；命中即返回 false（调用方不得打印该文本）。
     * 注意：这只是最后一道防线，不能替代“根本不把敏感值拼进日志字符串”。
     */
    fun isSafeForLog(text: String, sensitiveValues: List<String>): Boolean =
        sensitiveValues.none { it.isNotEmpty() && text.contains(it) }
}
