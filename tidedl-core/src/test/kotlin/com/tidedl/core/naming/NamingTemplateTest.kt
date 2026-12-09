package com.tidedl.core.naming

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.naming.NamingTemplate.Vars

/** 命名归档模板测试：清理、截断、同名、默认模板渲染。 */
object NamingTemplateTest {

    fun runAll(): TestReport {
        val h = TestHarness("NamingTemplateTest")

        // 非法字符清理
        h.eq(
            "非法字符 → 下划线",
            "A_B_C_D_E_F_G_H_I",
            NamingTemplate.sanitizeComponent("A/B:C*D?E\"F<G>H|I"),
        )
        h.eq("首尾空格与点去掉", "标题", NamingTemplate.sanitizeComponent("  标题...  "))
        h.eq("空白压缩", "a b c", NamingTemplate.sanitizeComponent("a   b\tc"))
        h.eq("空标题 → 空串", "", NamingTemplate.sanitizeComponent(null))

        // 日期归一化
        h.eq("yyyyMMdd → yyyy-MM-dd", "2026-12-06", NamingTemplate.normalizeDate("20261206"))
        h.eq("斜杠日期 → 横杠", "2026-12-06", NamingTemplate.normalizeDate("2026/12/06"))
        h.eq("已是标准格式不动", "2026-12-06", NamingTemplate.normalizeDate("2026-12-06"))

        // 默认模板渲染（计划书第 4 章原文模板）
        h.eq(
            "视频默认模板",
            "Kurzgesagt/2026-12-06 宇宙的尽头 [1080p].mp4",
            NamingTemplate.videoPath(
                Vars(author = "Kurzgesagt", date = "20261206", title = "宇宙的尽头", quality = "1080p", ext = "mp4"),
            ),
        )
        h.eq(
            "无画质时不留空括号",
            "作者/2026-12-06 标题.mp4",
            NamingTemplate.videoPath(Vars(author = "作者", date = "2026-12-06", title = "标题", ext = "mp4")),
        )
        h.eq(
            "图集默认模板",
            "pixiv/米山舞/12345678/001.jpg",
            NamingTemplate.galleryPath(
                Vars(site = "pixiv", author = "米山舞", postId = "12345678", index = 1, ext = "jpg"),
            ),
        )
        h.eq(
            "音频默认模板",
            "播客小站/2026-12-01 第 42 期：深夜电台.mp3",
            NamingTemplate.audioPath(
                Vars(author = "播客小站", date = "2026-12-01", title = "第 42 期：深夜电台", ext = "mp3"),
            ),
        )
        h.eq(
            "标题非法字符在模板里也被清理",
            "作者/2026-12-06 A_B.mp4",
            NamingTemplate.videoPath(Vars(author = "作者", date = "2026-12-06", title = "A/B", ext = "mp4")),
        )
        h.eq(
            "空标题/空作者用占位",
            "未知作者/2026-12-06 未知标题.mp4",
            NamingTemplate.videoPath(Vars(date = "2026-12-06", ext = "mp4")),
        )

        // 长度截断：文件名段（含扩展名）截断后保留扩展名。
        val longTitle = "很长的标题".repeat(30) // 150 字符
        val longPath = NamingTemplate.videoPath(
            Vars(author = "作者", date = "2026-12-06", title = longTitle, quality = "1080p", ext = "mp4"),
        )
        val fileSegment = longPath.substringAfterLast('/')
        h.check("超长标题被截断", fileSegment.length <= 105)
        h.check("截断后保留扩展名", fileSegment.endsWith(".mp4"))
        h.check("截断处有省略号", "…" in fileSegment)

        // 同名加序号
        val existing = setOf("作者/标题.mp4", "作者/标题 (2).mp4")
        h.eq(
            "不存在时原样返回",
            "作者/新标题.mp4",
            NamingTemplate.resolveUniquePath("作者/新标题.mp4", existing),
        )
        h.eq(
            "已存在加 (2)",
            "作者/标题 (2).mp4",
            NamingTemplate.resolveUniquePath("作者/标题.mp4", setOf("作者/标题.mp4")),
        )
        h.eq(
            "(2) 也存在则加 (3)",
            "作者/标题 (3).mp4",
            NamingTemplate.resolveUniquePath("作者/标题.mp4", existing),
        )

        // 示例函数自洽（设置页预览用）
        val examples = NamingTemplate.examples()
        h.eq("示例有 3 条", 3, examples.size)
        h.check("视频示例含 1080p", "[1080p]" in (examples["视频"] ?: ""))
        return h.report()
    }
}
