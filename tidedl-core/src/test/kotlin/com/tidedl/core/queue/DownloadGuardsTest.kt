package com.tidedl.core.queue

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.EngineId
import com.tidedl.core.router.MediaKind

/**
 * 下载守卫测试：失败链接脱敏/去重、重复判定各口径、快速计划各分支。
 */
object DownloadGuardsTest {

    fun runAll(): TestReport {
        val h = TestHarness("DownloadGuardsTest")
        failedLinkTests(h)
        duplicateTests(h)
        identityTests(h)
        quickPlanTests(h)
        return h.report()
    }

    // ------------------------------------------------------------------
    private fun record(
        normalizedUrl: String,
        attempts: Int = 1,
        failedAtMillis: Long = 1_000L,
        reason: String = "网络错误",
    ) = FailedLinkRecord(
        url = normalizedUrl,
        normalizedUrl = normalizedUrl,
        title = "标题-$normalizedUrl",
        reason = reason,
        failedAtMillis = failedAtMillis,
        attempts = attempts,
        source = "quick",
    )

    private fun failedLinkTests(h: TestHarness) {
        // --- sanitizeUrl：去敏感参数、保留正常参数 ---
        h.eq(
            "去 token 保留 v",
            "https://www.youtube.com/watch?v=abc123",
            FailedLinkPolicy.sanitizeUrl("https://www.youtube.com/watch?v=abc123&token=sekret"),
        )
        h.eq(
            "敏感键大小写不敏感且含片段即删",
            "https://example.com/a?x=1",
            FailedLinkPolicy.sanitizeUrl(
                "https://example.com/a?X-Amz-Signature=zzz&AccessToken=yyy&x=1&expires=999",
            ),
        )
        h.eq(
            "全部参数敏感时不留问号",
            "https://example.com/a",
            FailedLinkPolicy.sanitizeUrl("https://example.com/a?auth=1&session_id=2&api_key=3"),
        )
        h.eq(
            "无 query 原样保留",
            "https://x.com/user/status/123",
            FailedLinkPolicy.sanitizeUrl("https://x.com/user/status/123"),
        )
        h.eq(
            "fragment 去掉（防隐式 token）",
            "https://example.com/cb?code=ok",
            FailedLinkPolicy.sanitizeUrl("https://example.com/cb?code=ok#access_token=sekret"),
        )
        h.eq(
            "userinfo 整段去掉",
            "https://example.com/a?x=1",
            FailedLinkPolicy.sanitizeUrl("https://user:p4ss@example.com/a?x=1"),
        )
        h.eq(
            "无值参数保留、敏感无值参数删除",
            "https://example.com/a?flag",
            FailedLinkPolicy.sanitizeUrl("https://example.com/a?flag&cookie"),
        )
        // --- sanitizeUrl：含空白也脱敏（取首个 URL token，绝不原样返回） ---
        h.eq(
            "首尾空白的链接照常脱敏",
            "https://example.com/a?x=1",
            FailedLinkPolicy.sanitizeUrl("  https://example.com/a?x=1&token=sekret \n"),
        )
        h.eq(
            "分享文案混链接只留脱敏后链接",
            "https://example.com/a?x=1",
            FailedLinkPolicy.sanitizeUrl("看看这个 https://example.com/a?x=1&token=sekret 好看"),
        )
        h.eq(
            "链接后跟说明文字不带 token 落盘",
            "https://example.com/a",
            FailedLinkPolicy.sanitizeUrl("https://example.com/a?auth=sekret 下载失败了"),
        )
        h.check(
            "换行分隔时 token 不残留",
            "sekret" !in FailedLinkPolicy.sanitizeUrl(
                "失败链接：\nhttps://user:p4ss@example.com/a?token=sekret#access_token=sekret2\n请重试",
            ),
        )
        h.eq(
            "多链接取首个并脱敏",
            "https://example.com/a",
            FailedLinkPolicy.sanitizeUrl(
                "https://example.com/a?token=one https://example.com/b?token=two",
            ),
        )
        h.eq("纯空白输入返回空串", "", FailedLinkPolicy.sanitizeUrl("  \n\t "))
        h.eq(
            "只有 query 的输入不带出 token",
            "",
            FailedLinkPolicy.sanitizeUrl("?token=sekret"),
        )
        val illegal = "不是链接 " + "x".repeat(3000)
        h.eq(
            "非法 URL 原样截断 2048",
            2048,
            FailedLinkPolicy.sanitizeUrl(illegal).length,
        )
        h.check(
            "超长合法 URL 脱敏后截断 2048",
            FailedLinkPolicy.sanitizeUrl(
                "https://example.com/" + "a".repeat(3000) + "?token=sekret",
            ).length == 2048,
        )

        // --- sanitizeReason ---
        val cookieReason = FailedLinkPolicy.sanitizeReason(
            "HTTP 403\nCookie: sessionid=abc123; csrftoken=xyz789",
        )
        h.check("Cookie 头被抹掉", "abc123" !in cookieReason && "xyz789" !in cookieReason)
        h.check("Cookie 头外的原因保留", "HTTP 403" in cookieReason)
        val authReason = FailedLinkPolicy.sanitizeReason("Authorization: Bearer abcdefghij")
        h.check("Authorization 头被抹掉", "abcdefghij" !in authReason)
        val kvReason = FailedLinkPolicy.sanitizeReason("请求失败 token=sekret123 请重试")
        h.check("敏感键值只抹值", "sekret123" !in kvReason && "token=" in kvReason)
        val longToken = "A".repeat(64)
        val longReason = FailedLinkPolicy.sanitizeReason("错误码 $longToken 结束")
        h.check("长 token 串被抹掉", longToken !in longReason && "结束" in longReason)
        h.eq(
            "普通原因原样保留",
            "网络连接超时，请重试",
            FailedLinkPolicy.sanitizeReason("网络连接超时，请重试"),
        )
        h.eq(
            "原因截断 300 字符",
            300,
            FailedLinkPolicy.sanitizeReason("错".repeat(500)).length,
        )

        // --- upsert / remove ---
        val a = record("https://example.com/a")
        val b = record("https://example.com/b")
        var list = FailedLinkPolicy.upsert(emptyList(), a)
        list = FailedLinkPolicy.upsert(list, b)
        h.eq("新记录置顶", listOf(b.normalizedUrl, a.normalizedUrl), list.map { it.normalizedUrl })
        h.eq("首次 attempts 保留", 1, list[0].attempts)

        val aRetry = record("https://example.com/a", attempts = 1, failedAtMillis = 2_000L, reason = "又失败了")
        list = FailedLinkPolicy.upsert(list, aRetry)
        h.eq("同链接去重不增条数", 2, list.size)
        h.eq("重试记录置顶", a.normalizedUrl, list[0].normalizedUrl)
        h.eq("attempts 累加旧+1", 2, list[0].attempts)
        h.eq("原因更新为最新", "又失败了", list[0].reason)
        list = FailedLinkPolicy.upsert(list, record("https://example.com/a"))
        h.eq("再次失败 attempts 再累加", 3, list[0].attempts)

        val capped = (1..5).fold(emptyList<FailedLinkRecord>()) { acc, i ->
            FailedLinkPolicy.upsert(acc, record("https://example.com/$i"), cap = 3)
        }
        h.eq("超 cap 截尾", 3, capped.size)
        h.eq(
            "截尾丢最旧、留最新三条",
            listOf("https://example.com/5", "https://example.com/4", "https://example.com/3"),
            capped.map { it.normalizedUrl },
        )
        h.eq("默认 cap 50", 50, FailedLinkPolicy.DEFAULT_CAP)

        val original = listOf(a, b)
        val afterRemove = FailedLinkPolicy.remove(original, a.normalizedUrl)
        h.eq("remove 删除目标", listOf(b.normalizedUrl), afterRemove.map { it.normalizedUrl })
        h.eq("remove 不改入参（不可变）", 2, original.size)
        h.eq(
            "remove 不存在的链接原样返回",
            2,
            FailedLinkPolicy.remove(original, "https://example.com/zzz").size,
        )
    }

    // ------------------------------------------------------------------
    private fun existing(
        normalizedUrl: String = "https://x.com/u/status/1",
        siteId: String? = "x",
        postId: String? = "1",
        engine: EngineId = EngineId.YTDLP,
        type: MediaKind = MediaKind.MIXED_POST,
        formatId: String? = null,
        status: TaskStatus = TaskStatus.COMPLETED,
        title: String? = "已有标题",
    ) = ExistingDownload(normalizedUrl, siteId, postId, engine, type, formatId, status, title)

    private fun candidate(
        normalizedUrl: String = "https://x.com/u/status/1",
        siteId: String? = "x",
        postId: String? = "1",
        engine: EngineId = EngineId.YTDLP,
        type: MediaKind = MediaKind.MIXED_POST,
        formatId: String? = null,
    ) = DownloadCandidate(normalizedUrl, siteId, postId, engine, type, formatId)

    private fun duplicateTests(h: TestHarness) {
        // --- 基本：同 URL 已完成 / 活跃中 ---
        h.eq(
            "同 URL 已完成提示已下载",
            DuplicateDecision.PROMPT_COMPLETED,
            DuplicatePolicy.decide(candidate(), listOf(existing())),
        )
        for (status in listOf(TaskStatus.QUEUED, TaskStatus.DOWNLOADING, TaskStatus.PAUSED)) {
            h.eq(
                "同 URL 状态 $status 提示已在队列",
                DuplicateDecision.PROMPT_ACTIVE,
                DuplicatePolicy.decide(candidate(), listOf(existing(status = status))),
            )
        }
        h.eq(
            "无已有任务放行",
            DuplicateDecision.ALLOW,
            DuplicatePolicy.decide(candidate(), emptyList()),
        )
        h.eq(
            "不同 URL 且不同帖子放行",
            DuplicateDecision.ALLOW,
            DuplicatePolicy.decide(
                candidate(normalizedUrl = "https://x.com/u/status/2", postId = "2"),
                listOf(existing()),
            ),
        )

        // --- siteId+postId 匹配（URL 不同也能认出） ---
        h.eq(
            "URL 不同但 site+post 相同算重复",
            DuplicateDecision.PROMPT_COMPLETED,
            DuplicatePolicy.decide(
                candidate(normalizedUrl = "https://twitter.com/u/status/1?s=20"),
                listOf(existing()),
            ),
        )
        h.eq(
            "postId 缺失时只靠 URL、URL 不同放行",
            DuplicateDecision.ALLOW,
            DuplicatePolicy.decide(
                candidate(normalizedUrl = "https://x.com/u/status/9", postId = null),
                listOf(existing(postId = null)),
            ),
        )

        // --- 引擎不同不算重复 ---
        h.eq(
            "同帖图片引擎与视频引擎共存",
            DuplicateDecision.ALLOW,
            DuplicatePolicy.decide(
                candidate(engine = EngineId.NATIVE_IMAGE, type = MediaKind.GALLERY),
                listOf(existing(engine = EngineId.YTDLP)),
            ),
        )

        // --- 音频/视频互不算重复 ---
        h.eq(
            "已有视频、再下音频版放行",
            DuplicateDecision.ALLOW,
            DuplicatePolicy.decide(
                candidate(type = MediaKind.AUDIO),
                listOf(existing(type = MediaKind.VIDEO)),
            ),
        )
        h.eq(
            "已有混合帖视频、再下音频版放行",
            DuplicateDecision.ALLOW,
            DuplicatePolicy.decide(
                candidate(type = MediaKind.AUDIO),
                listOf(existing(type = MediaKind.MIXED_POST)),
            ),
        )
        h.eq(
            "已有音频、再下视频版放行",
            DuplicateDecision.ALLOW,
            DuplicatePolicy.decide(
                candidate(type = MediaKind.VIDEO),
                listOf(existing(type = MediaKind.AUDIO)),
            ),
        )
        h.eq(
            "音频对音频算重复",
            DuplicateDecision.PROMPT_COMPLETED,
            DuplicatePolicy.decide(
                candidate(type = MediaKind.AUDIO),
                listOf(existing(type = MediaKind.AUDIO)),
            ),
        )

        // --- 格式口径 ---
        h.eq(
            "格式不同（换清晰度）放行",
            DuplicateDecision.ALLOW,
            DuplicatePolicy.decide(
                candidate(formatId = "137+140"),
                listOf(existing(formatId = "136+140")),
            ),
        )
        h.eq(
            "格式相同算重复",
            DuplicateDecision.PROMPT_COMPLETED,
            DuplicatePolicy.decide(
                candidate(formatId = "137+140"),
                listOf(existing(formatId = "137+140")),
            ),
        )
        h.eq(
            "候选预设空格式视为同格式",
            DuplicateDecision.PROMPT_COMPLETED,
            DuplicatePolicy.decide(
                candidate(formatId = null),
                listOf(existing(formatId = "137+140")),
            ),
        )
        h.eq(
            "已有预设空格式视为同格式",
            DuplicateDecision.PROMPT_COMPLETED,
            DuplicatePolicy.decide(
                candidate(formatId = "137+140"),
                listOf(existing(formatId = null)),
            ),
        )

        // --- 失败/取消不拦 ---
        for (status in listOf(TaskStatus.FAILED, TaskStatus.CANCELLED)) {
            h.eq(
                "已有任务 $status 不拦重下",
                DuplicateDecision.ALLOW,
                DuplicatePolicy.decide(candidate(), listOf(existing(status = status))),
            )
        }

        // --- ACTIVE 优先于 COMPLETED + findMatch ---
        val done = existing(status = TaskStatus.COMPLETED, title = "已完成的那条")
        val active = existing(status = TaskStatus.DOWNLOADING, title = "正在下的那条")
        h.eq(
            "ACTIVE 优先于 COMPLETED",
            DuplicateDecision.PROMPT_ACTIVE,
            DuplicatePolicy.decide(candidate(), listOf(done, active)),
        )
        h.eq(
            "findMatch 返回 ACTIVE 那条供 UI 显示",
            "正在下的那条",
            DuplicatePolicy.findMatch(candidate(), listOf(done, active))?.title,
        )
        h.eq(
            "只有 COMPLETED 时 findMatch 返回它",
            "已完成的那条",
            DuplicatePolicy.findMatch(candidate(), listOf(done))?.title,
        )
        h.eq(
            "无重复时 findMatch 为 null",
            null,
            DuplicatePolicy.findMatch(candidate(), listOf(existing(status = TaskStatus.FAILED))),
        )
    }

    // ------------------------------------------------------------------
    private fun identityTests(h: TestHarness) {
        fun task(
            id: String = "t1",
            normalizedUrl: String = "https://www.youtube.com/playlist?list=PL1",
            engine: EngineId = EngineId.YTDLP,
            type: MediaKind = MediaKind.PLAYLIST,
            formatId: String? = null,
            playlistIndex: Int? = 3,
        ) = DownloadTask(
            id = id,
            sourceUrl = normalizedUrl,
            normalizedUrl = normalizedUrl,
            engine = engine,
            type = type,
            selectedFormatId = formatId,
            playlistIndex = playlistIndex,
        )

        h.check("全维度相同是同一下载", isSameDownloadIdentity(task(), task(id = "t2")))
        h.check(
            "播放列表不同 index 不是同一下载",
            !isSameDownloadIdentity(task(), task(playlistIndex = 4)),
        )
        h.check(
            "播放列表 index 有无不同不是同一下载",
            !isSameDownloadIdentity(task(), task(playlistIndex = null)),
        )
        h.check(
            "视频与音频不是同一下载",
            !isSameDownloadIdentity(
                task(type = MediaKind.VIDEO, playlistIndex = null),
                task(type = MediaKind.AUDIO, playlistIndex = null),
            ),
        )
        h.check(
            "不同格式不是同一下载",
            !isSameDownloadIdentity(task(formatId = "137+140"), task(formatId = "136+140")),
        )
        h.check(
            "预设与指定格式不是同一下载",
            !isSameDownloadIdentity(task(formatId = null), task(formatId = "137+140")),
        )
        h.check(
            "预设 null 与空白视为同为预设",
            isSameDownloadIdentity(task(formatId = null), task(formatId = "  ")),
        )
        h.check(
            "不同引擎不是同一下载",
            !isSameDownloadIdentity(task(), task(engine = EngineId.NATIVE_IMAGE)),
        )
        h.check(
            "不同链接不是同一下载",
            !isSameDownloadIdentity(
                task(),
                task(normalizedUrl = "https://www.youtube.com/playlist?list=PL2"),
            ),
        )
        h.check(
            "空链接相等也不算同一下载",
            !isSameDownloadIdentity(task(normalizedUrl = ""), task(normalizedUrl = "")),
        )

        // 候选/已有视图版口径一致。
        h.check(
            "候选与已有全同是同一下载",
            isSameDownloadIdentity(
                candidate(formatId = "137+140").copy(playlistIndex = 3),
                existing(formatId = "137+140").copy(playlistIndex = 3),
            ),
        )
        h.check(
            "候选与已有 index 不同不是同一下载",
            !isSameDownloadIdentity(
                candidate().copy(playlistIndex = 3),
                existing().copy(playlistIndex = 4),
            ),
        )
        h.check(
            "候选视频与已有音频不是同一下载",
            !isSameDownloadIdentity(
                candidate(type = MediaKind.VIDEO),
                existing(type = MediaKind.AUDIO),
            ),
        )
    }

    // ------------------------------------------------------------------
    private fun quickPlanTests(h: TestHarness) {
        fun plan(
            kind: MediaKind,
            imageOnly: Boolean = false,
            direct: Boolean = false,
            deferred: Boolean = false,
        ) = QuickDownloadPolicy.plan(kind, imageOnly, direct, deferred)

        h.eq("直链图片直接入队", QuickPlan.DIRECT_IMAGE,
            plan(MediaKind.GALLERY, direct = true))
        h.eq("直链图片优先于延期标记", QuickPlan.DIRECT_IMAGE,
            plan(MediaKind.GALLERY, direct = true, deferred = true))
        h.eq("延期图集纯图提示延期", QuickPlan.DEFERRED_NOTICE,
            plan(MediaKind.GALLERY, deferred = true))
        h.eq("延期图集只要图提示延期", QuickPlan.DEFERRED_NOTICE,
            plan(MediaKind.MIXED_POST, imageOnly = true, deferred = true))
        h.eq("延期混合帖非只要图先下视频", QuickPlan.ENQUEUE_VIDEO,
            plan(MediaKind.MIXED_POST, deferred = true))
        h.eq("延期播放列表回落预设", QuickPlan.FALLBACK_PRESET,
            plan(MediaKind.PLAYLIST, deferred = true))
        h.eq("只要图后台抽图", QuickPlan.BACKGROUND_IMAGE_EXTRACTION,
            plan(MediaKind.MIXED_POST, imageOnly = true))
        h.eq("纯图集后台抽图", QuickPlan.BACKGROUND_IMAGE_EXTRACTION,
            plan(MediaKind.GALLERY))
        h.eq("混合帖视频入队+图片后台", QuickPlan.ENQUEUE_VIDEO_WITH_BACKGROUND_IMAGES,
            plan(MediaKind.MIXED_POST))
        h.eq("播放列表回落预设", QuickPlan.FALLBACK_PRESET,
            plan(MediaKind.PLAYLIST))
        h.eq("视频直接入队", QuickPlan.ENQUEUE_VIDEO,
            plan(MediaKind.VIDEO))
        h.eq("音频直接入队", QuickPlan.ENQUEUE_VIDEO,
            plan(MediaKind.AUDIO))
        h.eq("未知站直接入队试 yt-dlp", QuickPlan.ENQUEUE_VIDEO,
            plan(MediaKind.UNSUPPORTED))
    }
}
