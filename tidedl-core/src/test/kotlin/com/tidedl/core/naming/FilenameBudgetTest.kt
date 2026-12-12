package com.tidedl.core.naming

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport

/**
 * 文件名字节预算测试（第四轮修复）。
 * 真实事故用例：2026-12-12 用户真机 X 视频长中文标题，
 * `%(title).200B [id].fhls-audio-128000-Audio.mp4.part-Frag6.part`
 * 共 267 字节 > 255，Errno 36。
 */
object FilenameBudgetTest {

    // 事故标题（yt-dlp 对 X 推文生成的 title：作者 - 正文），UTF-8 正好 200 字节。
    private const val INCIDENT_TITLE =
        "露娜耶s - 时常都觉得自己好没用  什么事都无法做到 无法控制 好的就珍惜 " +
            "坏的做什么都不能改变 从小到大什么事都不能自己掌控 只能服从别人的意志"
    private const val INCIDENT_ID = "2130906662970253312"

    /** 模拟 yt-dlp 落盘名：模板渲染 + 格式后缀 + 分片后缀。 */
    private fun simulate(template: String, title: String, id: String): String {
        // 只模拟本测试用到的占位符：%(title).NB / %(title)s / [%(id)s] / .%(ext)s
        val titleCap = Regex("""%\(title\)\.(\d+)B""").find(template)
            ?.groupValues?.get(1)?.toInt()
        val renderedTitle =
            if (titleCap != null) FilenameBudget.truncateUtf8(title, titleCap) else title
        var name = template
            .replace(Regex("""%\(title\)(?:\.\d+B|s)"""), renderedTitle)
            .replace("%(id)s", id)
            .replace("%(ext)s", "mp4")
        // yt-dlp 合并分轨插入 .f<format_id>，分片下载追加 .part-FragN.part
        name = name.replace(".mp4", ".fhls-audio-128000-Audio.mp4.part-Frag10.part")
        return name
    }

    fun runAll(): TestReport {
        val h = TestHarness("FilenameBudgetTest")

        h.eq("事故标题正好 200 字节", 200, FilenameBudget.utf8Bytes(INCIDENT_TITLE))

        // 旧模板复现事故：267 字节超限。
        val oldName = simulate("%(title).200B [%(id)s].%(ext)s", INCIDENT_TITLE, INCIDENT_ID)
        h.check(
            "旧模板 .200B 复现超限（${FilenameBudget.utf8Bytes(oldName)} 字节 > 255）",
            FilenameBudget.utf8Bytes(oldName) > FilenameBudget.MAX_FILENAME_BYTES,
        )

        // 守卫改写旧默认模板后：≤255 字节且保留完整 [id]。
        val guarded = FilenameBudget.guardOutputTemplate("%(title).200B [%(id)s].%(ext)s")
        h.eq("旧默认模板被压到字节预算内", "%(title).146B [%(id)s].%(ext)s", guarded)
        val newName = simulate(guarded, INCIDENT_TITLE, INCIDENT_ID)
        h.check(
            "修复后文件名 ≤255 字节（实际 ${FilenameBudget.utf8Bytes(newName)}）",
            FilenameBudget.utf8Bytes(newName) <= FilenameBudget.MAX_FILENAME_BYTES,
        )
        h.check("修复后保留完整 [id]", "[$INCIDENT_ID]" in newName)
        h.check("修复后保留可读标题前缀", newName.startsWith("露娜耶s - 时常都觉得自己好没用"))

        // 新默认模板（BASENAME .140B）守卫不改动，probe 与下载一致。
        h.eq(
            "新默认模板原样通过",
            "%(title).140B [%(id)s].%(ext)s",
            FilenameBudget.guardOutputTemplate("%(title).140B [%(id)s].%(ext)s"),
        )
        val defaultName = simulate("%(title).140B [%(id)s].%(ext)s", INCIDENT_TITLE, INCIDENT_ID)
        h.check(
            "新默认模板事故标题 ≤255 字节（实际 ${FilenameBudget.utf8Bytes(defaultName)}）",
            FilenameBudget.utf8Bytes(defaultName) <= FilenameBudget.MAX_FILENAME_BYTES,
        )

        // 无上限自定义模板：长字段加上限，id/ext 不动。
        h.eq(
            "无上限 title 加字节上限",
            "%(title).146B [%(id)s].%(ext)s",
            FilenameBudget.guardOutputTemplate("%(title)s [%(id)s].%(ext)s"),
        )
        // 字符截断 .Ns 换成同数值 .NB（ASCII 不变，中文按字节）。
        h.eq(
            "字符截断 .100s → .100B",
            "%(title).100B.%(ext)s",
            FilenameBudget.guardOutputTemplate("%(title).100s.%(ext)s"),
        )
        // 同段两个长字段分摊预算，不叠加溢出。
        val twoFields = FilenameBudget.guardOutputTemplate("%(uploader)s - %(title)s [%(id)s].%(ext)s")
        val caps = Regex("""\.(\d+)B""").findAll(twoFields).map { it.groupValues[1].toInt() }.toList()
        h.check("双长字段各有上限", caps.size == 2)
        h.check("双长字段总预算不超限（$caps）", caps.sum() <= FilenameBudget.TEXT_BUDGET_BYTES)
        // 小上限不被反向放大。
        val smallKept = FilenameBudget.guardOutputTemplate("%(uploader).20B - %(title)s.%(ext)s")
        h.check("用户小上限保留", "%(uploader).20B" in smallKept)
        // 播放列表子目录段同样受守卫。
        h.eq(
            "播放列表目录段加上限",
            "%(playlist).150B/%(title).140B [%(id)s].%(ext)s",
            FilenameBudget.guardOutputTemplate("%(playlist)s/%(title).140B [%(id)s].%(ext)s"),
        )
        // 已合规的短模板/无长字段模板原样返回。
        h.eq(
            "短模板原样",
            "%(title).50B.%(ext)s",
            FilenameBudget.guardOutputTemplate("%(title).50B.%(ext)s"),
        )
        h.eq(
            "无长字段原样",
            "[%(id)s].%(ext)s",
            FilenameBudget.guardOutputTemplate("[%(id)s].%(ext)s"),
        )

        // truncateUtf8 不劈开多字节字符与代理对。
        val emoji = "标题🎬".repeat(50)
        val cut = FilenameBudget.truncateUtf8(emoji, 100)
        h.check("emoji 截断 ≤100 字节", FilenameBudget.utf8Bytes(cut) <= 100)
        h.check("emoji 截断无孤代理", cut.none { it.isHighSurrogate() && cut.indexOf(it) == cut.lastIndex })

        // NamingTemplate 段截断按字节：长中文作者目录段 ≤180 字节。
        val longAuthorPath = NamingTemplate.galleryPath(
            NamingTemplate.Vars(site = "x", author = "很长的作者名".repeat(30), postId = "123", index = 1, ext = "jpg"),
        )
        h.check(
            "长中文作者目录段 ≤180 字节",
            longAuthorPath.split('/').all { FilenameBudget.utf8Bytes(it) <= FilenameBudget.MAX_SEGMENT_BYTES },
        )
        val longTitlePath = NamingTemplate.videoPath(
            NamingTemplate.Vars(author = "作者", date = "2026-12-12", title = INCIDENT_TITLE.repeat(3), ext = "mp4"),
        )
        val fileSeg = longTitlePath.substringAfterLast('/')
        h.check(
            "长标题文件段 + .part ≤255 字节（实际 ${FilenameBudget.utf8Bytes(fileSeg) + 5}）",
            FilenameBudget.utf8Bytes(fileSeg) + ".part".length <= FilenameBudget.MAX_FILENAME_BYTES,
        )
        h.check("长标题文件段保留扩展名", fileSeg.endsWith(".mp4"))

        return h.report()
    }
}
