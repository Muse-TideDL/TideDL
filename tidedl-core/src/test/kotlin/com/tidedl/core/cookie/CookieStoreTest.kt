package com.tidedl.core.cookie

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.DownloadOptions
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.YtDlpEngine
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.router.MediaKind

/**
 * 加密 Cookie 存储测试（M1，R2）。
 *
 * 覆盖：密文 ≠ 明文、按站点隔离、保存/读取/删除/一键清除、
 * Netscape 导出格式、--cookies 对接（无临时路径时拒绝生成命令）、
 * 脱敏日志、临时文件用后删除。
 * 注意：这里只验证“结构性质”（加密抽象、隔离、格式、生命周期），
 * 不验证密码学强度——[TestOnlyXorCryptoProvider] 本身不是真加密，
 * 真加密强度由壳工程的 Keystore 实现保证。
 */
object CookieStoreTest {

    private fun youtubeCookies(): List<CookieEntry> = listOf(
        CookieEntry("SID", "yt-secret-value-1", ".youtube.com", "/", secure = true, httpOnly = true, expiresAtSeconds = 1790000000),
        CookieEntry("HSID", "yt-secret-value-2", ".youtube.com", "/", secure = true, httpOnly = true, expiresAtSeconds = 1790000000),
        CookieEntry("VISITOR_INFO", "yt-visitor", ".youtube.com", "/", secure = false, httpOnly = false, expiresAtSeconds = 0),
    )

    private fun pixivCookies(): List<CookieEntry> = listOf(
        CookieEntry("PHPSESSID", "px-secret-value-1", ".pixiv.net", "/", secure = true, httpOnly = true, expiresAtSeconds = 1790000000),
    )

    private fun vault(now: Long = 1_700_000_000_000L): CookieVault =
        CookieVault(InMemoryCookieStore(), TestOnlyXorCryptoProvider(), nowMillis = { now })

    /** 记录写/删调用的假临时文件写入器（不碰真实文件系统）。 */
    private class FakeWriter : TemporaryCookieFileWriter {
        val written = mutableMapOf<String, String>()
        val deleted = mutableListOf<String>()
        override fun writeTempFile(fileName: String, content: String): String {
            val path = "/tmp/fake-cache/$fileName"
            written[path] = content
            return path
        }

        override fun delete(path: String) {
            deleted += path
            written.remove(path)
        }
    }

    fun runAll(): TestReport {
        val h = TestHarness("CookieStoreTest")

        // --- 1. 密文不等于明文（占位加密可验证非明文存储） ---
        val crypto = TestOnlyXorCryptoProvider()
        val plain = CookieCodec.encode(youtubeCookies())
        val payload = crypto.encrypt(plain, "youtube".toByteArray(Charsets.UTF_8))
        h.check("密文字节不等于明文字节", !payload.ciphertext.contentEquals(plain))
        h.check("密文里找不到明文 Cookie 值", !payload.ciphertext.toString(Charsets.UTF_8).contains("yt-secret-value-1"))
        h.check("同一明文两次加密 IV 不同", crypto.encrypt(plain).iv.contentEquals(crypto.encrypt(plain).iv).not())
        h.check("同一明文两次加密密文不同", !crypto.encrypt(plain).ciphertext.contentEquals(crypto.encrypt(plain).ciphertext))
        h.check("解密还原与原文一致", crypto.decrypt(payload, "youtube".toByteArray(Charsets.UTF_8)).contentEquals(plain))
        h.check("AAD 换成别站后解密结果不再是原文", !crypto.decrypt(payload, "pixiv".toByteArray(Charsets.UTF_8)).contentEquals(plain))
        h.check("Base64 往返无损", Base64Util.decode(Base64Util.encode(payload.ciphertext)).contentEquals(payload.ciphertext))

        // --- 2. 编解码往返（含 % 转义；制表符/换行在 CookieEntry 构造时即被拒绝，
        //     编解码层的转义只用于解码外来数据，见下方的手工编码解码用例） ---
        val tricky = listOf(
            CookieEntry("weird", "a%100%b", ".example.com", "/p%ath", secure = true, httpOnly = false, expiresAtSeconds = 42),
        )
        h.eq("含 % 的 Cookie 值编解码往返一致", tricky, CookieCodec.decode(CookieCodec.encode(tricky)))
        // 外来编码里含 %09/%0A 时，解码还原出的值含制表符/换行——CookieEntry
        // 的构造校验会拒绝它（Netscape 格式写不下这种值），解码须抛异常
        // 而不是放行脏数据。
        val foreignEncoded = "example.com\t/\ta\tb%09c%0Ad\t1\t0\t42".toByteArray(Charsets.UTF_8)
        var decodeThrew = false
        try {
            CookieCodec.decode(foreignEncoded)
        } catch (e: IllegalArgumentException) {
            decodeThrew = true
        }
        h.check("解码出含制表符/换行的值时抛异常（不放行脏数据）", decodeThrew)

        // --- 3. 按站点隔离：A 站 Cookie 不泄露给 B 站 ---
        val v = vault()
        v.importCookies("youtube", youtubeCookies(), label = "YouTube 登录态")
        v.importCookies("pixiv", pixivCookies(), label = "Pixiv 登录态")
        val yt = v.loadCookies("youtube")
        val px = v.loadCookies("pixiv")
        h.eq("YouTube 读回 3 条", 3, yt.size)
        h.eq("Pixiv 读回 1 条", 1, px.size)
        h.check("YouTube 列表里没有 Pixiv 的 Cookie", yt.none { it.name == "PHPSESSID" })
        h.check("Pixiv 列表里没有 YouTube 的 Cookie", px.none { it.name == "SID" })
        h.check("YouTube 读回的值正确", yt.first { it.name == "SID" }.value == "yt-secret-value-1")
        h.check("导出 YouTube 不含 Pixiv 值", !v.exportNetscape("youtube").contains("px-secret-value-1"))
        h.check("导出 Pixiv 不含 YouTube 值", !v.exportNetscape("pixiv").contains("yt-secret-value-1"))
        h.eq("未知站点读回空列表", emptyList<CookieEntry>(), v.loadCookies("unknown-site"))
        h.check("YouTube 有可用 Cookie", v.hasUsableCookies("youtube"))
        h.check("未知站点无可用 Cookie", !v.hasUsableCookies("unknown-site"))

        // --- 4. 存储层：保存/读取/删除/一键清除；只存密文 ---
        val store = InMemoryCookieStore()
        val vault2 = CookieVault(store, TestOnlyXorCryptoProvider())
        val profile = vault2.importCookies("youtube", youtubeCookies())
        h.check("档案密文 Base64 解码后不等于明文", !Base64Util.decode(profile.ciphertextBase64).contentEquals(plain))
        h.check("档案密文 Base64 文本里找不到明文值", !profile.ciphertextBase64.contains("yt-secret-value-1"))
        h.check("档案 keyAlias 非空", profile.keyAlias.isNotBlank())
        h.eq("按 id 读回档案", profile, store.load(profile.id))
        h.eq("按站点列出 1 份档案", 1, store.listBySite("youtube").size)
        h.eq("别站列表为空", 0, store.listBySite("pixiv").size)
        h.eq("全部档案 1 份", 1, store.listAll().size)
        h.check("删除不存在返回 false", !store.delete("no-such-id"))
        h.check("删除存在返回 true", store.delete(profile.id))
        h.check("删除后读回为空", store.load(profile.id) == null)

        vault2.importCookies("youtube", youtubeCookies())
        vault2.importCookies("pixiv", pixivCookies())
        h.eq("清除某站只删该站", 1, vault2.deleteSite("pixiv"))
        h.check("被清除站点无 Cookie", vault2.loadCookies("pixiv").isEmpty())
        h.check("另一站点不受影响", vault2.loadCookies("youtube").size == 3)
        vault2.importCookies("pixiv", pixivCookies())
        h.eq("一键清除删掉全部 2 份", 2, vault2.clearAll())
        h.check("一键清除后两站都空", vault2.loadCookies("youtube").isEmpty() && vault2.loadCookies("pixiv").isEmpty())
        h.eq("空库一键清除返回 0", 0, vault2.clearAll())

        // --- 5. 同站重复导入覆盖旧档案；过期档案不可用 ---
        val store3 = InMemoryCookieStore()
        val vault3 = CookieVault(store3, TestOnlyXorCryptoProvider(), nowMillis = { 1_700_000_000_000L })
        vault3.importCookies("youtube", youtubeCookies().take(1))
        vault3.importCookies("youtube", youtubeCookies())
        h.eq("同站重复导入只保留最新 1 份档案", 1, store3.listBySite("youtube").size)
        h.eq("重复导入后读回最新内容 3 条", 3, vault3.loadCookies("youtube").size)
        val expired = CookieVault(InMemoryCookieStore(), TestOnlyXorCryptoProvider(), nowMillis = { 1_700_000_000_000L })
        expired.importCookies("youtube", youtubeCookies(), expiresAtMillis = 1_699_000_000_000L)
        h.check("过期档案不返回 Cookie", expired.loadCookies("youtube").isEmpty())
        h.check("过期档案 hasUsableCookies=false", !expired.hasUsableCookies("youtube"))

        // --- 6. Netscape 导出格式：两行文件头 + 每行 7 个制表符字段，无多余字段 ---
        val netscape = v.exportNetscape("youtube")
        val lines = netscape.split("\n").filter { it.isNotEmpty() }
        h.check("文件头第一行是 Netscape 声明", lines[0] == "# Netscape HTTP Cookie File")
        h.check("文件头第二行署名 TideDL", lines[1] == "# Auto-generated by TideDL built-in WebView")
        h.eq("3 条 Cookie 导出 3 行 + 2 行文件头", 5, lines.size)
        val sidLine = lines.first { it.contains("SID") }.split("\t")
        h.eq("每行恰好 7 个字段", 7, sidLine.size)
        h.eq("域名列", ".youtube.com", sidLine[0])
        h.eq("域名以 . 开头则 flag=TRUE", "TRUE", sidLine[1])
        h.eq("路径列", "/", sidLine[2])
        h.eq("secure 列", "TRUE", sidLine[3])
        h.eq("过期秒列", "1790000000", sidLine[4])
        h.eq("名字列", "SID", sidLine[5])
        h.eq("值列", "yt-secret-value-1", sidLine[6])
        val visitorLine = lines.first { it.contains("VISITOR_INFO") }.split("\t")
        h.eq("会话 Cookie 过期写 0", "0", visitorLine[4])
        h.eq("非 secure 列为 FALSE", "FALSE", visitorLine[3])
        h.check("导出不含 httpOnly 列（Netscape 格式无此列）", lines.none { it.contains("httpOnly") })
        val hostOnly = NetscapeCookieFile.render(listOf(CookieEntry("a", "b", "example.com")))
        h.check("不以 . 开头的域名 flag=FALSE", hostOnly.split("\n")[2].split("\t")[1] == "FALSE")

        // --- 7. --cookies 对接：无临时路径时拒绝生成命令 ---
        val ytDlp = YtDlpEngine(installedVersion = "2026.12.01")
        val task = DownloadTask.newQueued(
            sourceUrl = "https://www.youtube.com/watch?v=abc123",
            normalizedUrl = "https://www.youtube.com/watch?v=abc123",
            engine = EngineId.YTDLP,
            type = MediaKind.VIDEO,
            siteId = "youtube",
            title = "测试视频",
        )
        val noCookieArgs = ytDlp.buildCommandArgs(task, "/storage/TideDL", "{author}/{title}.mp4")
        h.check("无 Cookie 档案时不传 --cookies", "--cookies" !in noCookieArgs)
        var threw = false
        try {
            ytDlp.buildCommandArgs(
                task, "/storage/TideDL", "{author}/{title}.mp4",
                options = DownloadOptions(cookieProfileId = "cookie_1"),
            )
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        h.check("只传 cookieProfileId 不传临时路径时抛异常（拒绝默认明文路径）", threw)
        val withPathArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(cookieProfileId = "cookie_1"),
            cookieFilePath = "/tmp/fake-cache/tidedl-cookies-youtube.txt",
        )
        h.check("传临时路径时 --cookies 指向该路径", withPathArgs.contains("--cookies") && withPathArgs.contains("/tmp/fake-cache/tidedl-cookies-youtube.txt"))
        h.check("临时路径不是占位符也不是 cacheDir/cookies.txt", "/tmp/fake-cache/tidedl-cookies-youtube.txt" !in listOf("<cookie-file-for:cookie_1>") && !withPathArgs.contains("cacheDir/cookies.txt"))

        // --- 8. 临时文件生命周期：用后删除；block 抛异常也要删 ---
        val writer = FakeWriter()
        val usedPath = v.withTemporaryCookieFile("youtube", writer) { path ->
            h.check("block 内文件存在且内容是 Netscape 格式", writer.written[path]?.startsWith("# Netscape HTTP Cookie File") == true)
            path
        }
        h.check("withTemporaryCookieFile 返回 block 的结果", usedPath == "/tmp/fake-cache/tidedl-cookies-youtube.txt")
        h.check("block 结束后文件已删除", usedPath !in writer.written && usedPath in writer.deleted)
        var threwInBlock = false
        try {
            v.withTemporaryCookieFile("youtube", writer) { throw RuntimeException("模拟下载失败") }
        } catch (e: RuntimeException) {
            threwInBlock = true
        }
        h.check("block 抛异常时仍删除临时文件", threwInBlock && writer.deleted.size == 2)
        var threwNoCookie = false
        try {
            v.withTemporaryCookieFile("no-such-site", writer) { "unused" }
        } catch (e: IllegalStateException) {
            threwNoCookie = true
        }
        h.check("无可用 Cookie 时拒绝生成临时文件", threwNoCookie)

        // --- 9. 脱敏日志：描述里没有任何 Cookie 值/密文 ---
        val desc = v.safeDescription(profile)
        h.check("脱敏描述含站点", desc.contains("youtube"))
        h.check("脱敏描述含条数", desc.contains("cookies=3"))
        h.check("脱敏描述不含 Cookie 值", !desc.contains("yt-secret-value-1") && !desc.contains("yt-secret-value-2"))
        h.check("脱敏描述不含密文", !desc.contains(profile.ciphertextBase64))
        h.check("脱敏描述不含 IV", !desc.contains(profile.ivBase64))
        h.check("isSafeForLog 能拦住含敏感值的文本", !CookieSecurityRules.isSafeForLog("got SID=yt-secret-value-1", listOf("yt-secret-value-1")))
        h.check("isSafeForLog 放行脱敏文本", CookieSecurityRules.isSafeForLog(desc, listOf("yt-secret-value-1", profile.ciphertextBase64)))
        h.eq("禁令清单共 5 条", 5, CookieSecurityRules.ALL.size)

        // --- 10. Stage-0 Cookie 页：列出全部档案（只含元数据 + 密文，不解密） ---
        val v2 = vault()
        v2.importCookies("youtube", youtubeCookies())
        v2.importCookies("pixiv", pixivCookies())
        val all = v2.listAllProfiles()
        h.eq("listAllProfiles 应列出 2 个站点", 2, all.size)
        h.check(
            "listAllProfiles 含 youtube 与 pixiv",
            all.map { it.siteKey }.containsAll(listOf("youtube", "pixiv")),
        )
        h.check("列出的档案不含明文 Cookie 值", all.none { it.ciphertextBase64.contains("yt-secret-value-1") })
        v2.deleteSite("youtube")
        h.eq("删除 youtube 后只剩 1 个档案", 1, v2.listAllProfiles().size)
        h.eq("删除后剩下的应为 pixiv", "pixiv", v2.listAllProfiles().first().siteKey)

        return h.report()
    }
}
