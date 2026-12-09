package com.tidedl.core.engine

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.router.MediaKind

/**
 * 引擎参数映射 + 混合帖子拆分测试。
 * 注意：probe/download 本身是 TODO（需 youtubedl-android / Python 运行时），
 * 这里只测“已实现的部分”：buildCommandArgs 与 MixedPostSplitter。
 * 绝不用假 probe 数据冒充真实解析通过。
 */
object EngineArgsTest {

    private fun videoTask(): DownloadTask = DownloadTask.newQueued(
        sourceUrl = "https://www.youtube.com/watch?v=abc123",
        normalizedUrl = "https://www.youtube.com/watch?v=abc123",
        engine = EngineId.YTDLP,
        type = MediaKind.VIDEO,
        siteId = "youtube",
        title = "测试视频",
    )

    fun runAll(): TestReport {
        val h = TestHarness("EngineArgsTest")
        val ytDlp = YtDlpEngine(installedVersion = "2026.12.01", latestKnownVersion = "2026.12.01")
        val galleryDl = GalleryDlEngine(installedVersion = "1.28.0", latestKnownVersion = "1.28.0")
        val task = videoTask()

        // --- yt-dlp 参数映射 ---
        val bestArgs = ytDlp.buildCommandArgs(task, "/storage/TideDL", "{author}/{title}.mp4")
        h.check("默认不传 -f（让 yt-dlp 选最佳）", "-f" !in bestArgs)
        h.check("输出模板 -o 在参数里", bestArgs.contains("-o") && bestArgs.contains("/storage/TideDL/{author}/{title}.mp4"))
        h.check("源链接在参数末尾", bestArgs.last() == task.sourceUrl)

        val audioArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp3",
            options = DownloadOptions(audioOnly = true),
        )
        h.check("仅音频传 -x", "-x" in audioArgs)
        h.check("仅音频指定 mp3", audioArgs.contains("--audio-format") && audioArgs.contains("mp3"))

        val formatArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(selectedFormatId = "137+140"),
        )
        h.check("选中格式传 -f", formatArgs.contains("-f") && formatArgs.contains("137+140"))

        val subArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(subtitleLangs = listOf("zh-Hans", "en"), embedSubtitles = true),
        )
        h.check("字幕传 --write-subs/--embed-subs", "--write-subs" in subArgs && "--embed-subs" in subArgs)
        h.check("字幕语言逗号连接", subArgs.contains("zh-Hans,en"))

        val rangeArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(playlistRange = "1-20"),
        )
        h.check("播放列表范围传 -I", rangeArgs.contains("-I") && rangeArgs.contains("1-20"))

        // --- Q-13 闭合：与 Seal DownloadUtil.downloadVideo 逐项对照 ---
        h.check("默认恒加 --no-mtime", "--no-mtime" in bestArgs)
        h.check("视频默认恒加 --add-metadata/--no-embed-info-json/--embed-chapters",
            "--add-metadata" in bestArgs && "--no-embed-info-json" in bestArgs && "--embed-chapters" in bestArgs)
        h.check("默认不传 -S/aria2c/并发分片/归档/SponsorBlock/限速/代理/-4",
            "-S" !in bestArgs && "--downloader" !in bestArgs && "--concurrent-fragments" !in bestArgs &&
                "--download-archive" !in bestArgs && "--sponsorblock-remove" !in bestArgs &&
                "-r" !in bestArgs && "--proxy" !in bestArgs && "-4" !in bestArgs)

        val sorterArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(formatSorter = "res:1080,vcodec:h264"),
        )
        h.check("未选 -f 时排序器传 -S", sorterArgs.contains("-S") && sorterArgs.contains("res:1080,vcodec:h264"))
        val sorterShadowed = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(selectedFormatId = "137+140", formatSorter = "res:1080"),
        )
        h.check("显式 -f 时不传 -S（Seal 优先级）", "-S" !in sorterShadowed && sorterShadowed.contains("137+140"))

        val ariaArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(useAria2c = true, concurrentFragments = 8),
        )
        h.check("aria2c 传 --downloader libaria2c.so", ariaArgs.contains("--downloader") && ariaArgs.contains("libaria2c.so"))
        h.check("aria2c 优先，并发分片不传", "--concurrent-fragments" !in ariaArgs)
        val fragArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(concurrentFragments = 8),
        )
        h.check("无 aria2c 时并发分片传 --concurrent-fragments 8",
            fragArgs.contains("--concurrent-fragments") && fragArgs.contains("8"))
        val fragOne = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(concurrentFragments = 1),
        )
        h.check("并发分片为 1 时不传", "--concurrent-fragments" !in fragOne)

        val archiveArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(downloadArchiveFilePath = "/storage/TideDL/archive.txt"),
        )
        h.check("归档传 --download-archive", archiveArgs.contains("--download-archive") && archiveArgs.contains("/storage/TideDL/archive.txt"))

        val sbArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(sponsorBlockCategories = "default"),
        )
        h.check("SponsorBlock 传 --sponsorblock-remove", sbArgs.contains("--sponsorblock-remove") && sbArgs.contains("default"))

        val rateArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(maxDownloadRateKbps = 5000),
        )
        h.check("限速传 -r 5000K", rateArgs.contains("-r") && rateArgs.contains("5000K"))
        val rateBad = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(maxDownloadRateKbps = 0),
        )
        h.check("限速越界（0）不传 -r", "-r" !in rateBad)
        val rateHuge = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(maxDownloadRateKbps = 2_000_000),
        )
        h.check("限速越界（2000000）不传 -r", "-r" !in rateHuge)

        val netArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(proxyUrl = "http://127.0.0.1:8080", forceIpv4 = true, restrictFilenames = true, debug = true),
        )
        h.check("代理/IPv4/文件名限制/调试齐全",
            netArgs.contains("--proxy") && netArgs.contains("http://127.0.0.1:8080") &&
                "-4" in netArgs && "--restrict-filenames" in netArgs && "-v" in netArgs)

        val m4aArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.m4a",
            options = DownloadOptions(audioOnly = true, audioFormat = "m4a", embedMetadata = true),
        )
        h.check("仅音频可用 m4a", m4aArgs.contains("--audio-format") && m4aArgs.contains("m4a"))
        h.check("音频元数据嵌入三件套",
            "--embed-metadata" in m4aArgs && "--embed-thumbnail" in m4aArgs && "--convert-thumbnails" in m4aArgs)
        h.check("音频分支不加视频恒加项", "--add-metadata" !in m4aArgs && "--embed-chapters" !in m4aArgs)

        val autoSubArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(subtitleLangs = listOf("zh-Hans"), autoSubtitles = true, convertSubtitleFormat = "srt"),
        )
        h.check("自动字幕传 --write-auto-subs", "--write-auto-subs" in autoSubArgs)
        h.check("不含机器翻译时加 extractor-args",
            autoSubArgs.contains("--extractor-args") && autoSubArgs.contains("youtube:skip=translated_subs"))
        h.check("字幕转码传 --convert-subs srt", autoSubArgs.contains("--convert-subs") && autoSubArgs.contains("srt"))
        val badSubArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(subtitleLangs = listOf("en"), convertSubtitleFormat = "xyz"),
        )
        h.check("非法字幕转码格式不传 --convert-subs", "--convert-subs" !in badSubArgs)
        val translatedArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(subtitleLangs = listOf("en"), autoSubtitles = true, autoTranslatedSubtitles = true),
        )
        h.check("含机器翻译时不加 skip=translated_subs", "youtube:skip=translated_subs" !in translatedArgs)

        val thumbArgs = ytDlp.buildCommandArgs(
            task, "/storage/TideDL", "{author}/{title}.mp4",
            options = DownloadOptions(writeThumbnail = true),
        )
        h.check("写缩略图传 --write-thumbnail/--convert-thumbnails png",
            "--write-thumbnail" in thumbArgs && thumbArgs.contains("png"))

        // --- gallery-dl 参数映射 ---
        val galleryTask = task.copy(engine = EngineId.GALLERYDL, type = MediaKind.GALLERY)
        val gArgs = galleryDl.buildCommandArgs(
            galleryTask, "/storage/TideDL/pixiv", "{id}.{ext}",
            archiveFile = "/storage/TideDL/archive.txt",
            options = DownloadOptions(playlistRange = "1-20"),
        )
        h.check("图集传 -d 输出目录", gArgs.contains("-d") && gArgs.contains("/storage/TideDL/pixiv"))
        h.check("图集传 --download-archive", gArgs.contains("--download-archive"))
        h.check("图集范围传 --range", gArgs.contains("--range") && gArgs.contains("1-20"))
        h.check("图集传 -f 模板", gArgs.contains("-f") && gArgs.contains("{id}.{ext}"))

        // --- supports 方向（M1 方案 B：图片走原生提取器，gallery-dl 延期到 M2）---
        h.check("yt-dlp 支持 YouTube 视频", ytDlp.supports("https://www.youtube.com/watch?v=abc"))
        h.check("yt-dlp 不支持纯图集", !ytDlp.supports("https://www.pixiv.net/artworks/123"))
        h.check("M1 gallery-dl 未接入，不声称支持 Pixiv 图集", !galleryDl.supports("https://www.pixiv.net/artworks/123"))
        h.check("gallery-dl 不支持纯视频", !galleryDl.supports("https://www.youtube.com/watch?v=abc"))
        h.check("yt-dlp 声称支持混合帖子（视频部分），gallery-dl 在 M1 未接入", ytDlp.supports("https://x.com/u/status/1") && !galleryDl.supports("https://x.com/u/status/1"))

        // --- 版本检查 ---
        h.eq("yt-dlp 无更新时 updateAvailable=false", false, ytDlp.checkForUpdate().updateAvailable)
        val outdated = YtDlpEngine(installedVersion = "2025.01.01", latestKnownVersion = "2026.12.01")
        h.eq("yt-dlp 有更新时 updateAvailable=true", true, outdated.checkForUpdate().updateAvailable)

        // --- 混合帖子拆分 ---
        val parent = DownloadTask.newQueued(
            sourceUrl = "https://x.com/user/status/123",
            normalizedUrl = "https://x.com/user/status/123",
            engine = EngineId.YTDLP,
            type = MediaKind.MIXED_POST,
            siteId = "x",
            title = "一条混合帖子",
        )
        val probe = ProbeResult(
            sourceUrl = parent.sourceUrl,
            siteId = "x",
            title = "一条混合帖子",
            author = "user",
            mediaItems = listOf(
                MediaItem("img1", MediaKind.GALLERY, "ref-img1", ext = "jpg", preferredEngine = EngineId.NATIVE_IMAGE),
                MediaItem("img2", MediaKind.GALLERY, "ref-img2", ext = "jpg", preferredEngine = EngineId.NATIVE_IMAGE),
                MediaItem("vid1", MediaKind.VIDEO, "ref-vid1", ext = "mp4", preferredEngine = EngineId.YTDLP),
            ),
        )
        var idSeq = 0
        val plan = MixedPostSplitter.split(probe, parent) { "child-${++idSeq}" }
        h.eq("混合帖子拆成 2 个子任务", 2, plan.subtasks.size)
        h.eq("确实拆分", true, plan.split)
        h.check("子任务共享 groupId", plan.subtasks.all { it.groupId == plan.groupId })
        h.check("子任务指回父任务", plan.subtasks.all { it.parentTaskId == parent.id })
        h.eq("视频子任务走 yt-dlp", EngineId.YTDLP, plan.subtasks.first { it.type == MediaKind.VIDEO }.engine)
        h.eq("图片子任务走原生图片提取器", EngineId.NATIVE_IMAGE, plan.subtasks.first { it.type == MediaKind.GALLERY }.engine)
        h.eq("图片子任务含 2 项", 2, plan.subtasks.first { it.type == MediaKind.GALLERY }.mediaItemCount)
        h.eq("视频子任务含 1 项", 1, plan.subtasks.first { it.type == MediaKind.VIDEO }.mediaItemCount)
        h.check("图片子任务标题带（图片）", plan.subtasks.first { it.type == MediaKind.GALLERY }.title?.endsWith("（图片）") == true)
        h.check("视频子任务标题带（视频）", plan.subtasks.first { it.type == MediaKind.VIDEO }.title?.endsWith("（视频）") == true)

        // 空预览 → 空计划 + 警告，不建任务。
        val emptyPlan = MixedPostSplitter.split(probe.copy(mediaItems = emptyList()), parent)
        h.eq("空预览不建子任务", 0, emptyPlan.subtasks.size)
        h.check("空预览有警告", emptyPlan.warnings.isNotEmpty())

        // 单引擎内容不拆分。
        val singlePlan = MixedPostSplitter.single(probe.copy(mediaItems = probe.mediaItems.take(1)), parent.copy(type = MediaKind.GALLERY))
        h.eq("单图集不拆分", 1, singlePlan.subtasks.size)
        h.eq("单图集 split=false", false, singlePlan.split)
        h.eq("单图集走原生图片提取器", EngineId.NATIVE_IMAGE, singlePlan.subtasks.first().engine)
        return h.report()
    }
}
