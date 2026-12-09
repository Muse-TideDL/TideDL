package com.tidedl.core.engine

import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.router.LinkRouter
import com.tidedl.core.router.MediaKind

/**
 * yt-dlp 引擎骨架（音视频引擎，计划书第 3、6 章）。
 *
 * 真实调用链（TODO，接入 Seal 壳时实现）：
 * 1. 复用 Seal 同源路线 `youtubedl-android`：它把 yt-dlp + Python 运行时 +
 *    FFmpeg + aria2c 打包进 Android（Seal 的 Downloader/DownloaderV2 即此路线）。
 *    本模块不直接依赖它——壳工程引入依赖后，在此处把 [YoutubeDL] 调用接进来。
 * 2. probe：`yt-dlp --dump-single-json --no-playlist <url>`，解析 JSON 得
 *    标题/作者/时长/格式列表（映射到 [ProbeResult]/[FormatOption]）。
 * 3. download：按 [buildCommandArgs] 生成的参数执行，进度从 yt-dlp 的
 *    progress hook 回调到 [ProgressListener]；断点续传靠 yt-dlp 自身的
 *    `.part` 文件（不要自己删 .part）。
 * 4. 更新：`yt-dlp --update` 或走 [com.tidedl.core.update.KernelUpdater]，
 *    更新失败要回滚（见 KernelUpdater）。
 *
 * 本文件已实现且可单测的部分：[supports] 与 [buildCommandArgs]
 * （纯参数映射，不碰运行时）。未实现的部分明确抛 [NotImplementedError]，
 * 绝不静默返回假数据——假成功比明确失败更伤口碑。
 */
class YtDlpEngine(
    /** 供测试注入的版本号；真实实现应从 youtubedl-android 读实际版本。 */
    private val installedVersion: String = "not installed",
    /** 供测试注入的最新版本号；真实实现应联网查询。 */
    private val latestKnownVersion: String? = null,
) : Engine {

    override val id: EngineId = EngineId.YTDLP
    override val displayName: String = "yt-dlp"

    override fun supports(url: String): Boolean {
        val result = LinkRouter.route(url)
        // yt-dlp 覆盖：视频 / 音频 / 播放列表，以及混合帖子里的视频部分。
        // 图集（纯图片）不归它管；未知站允许通用 probe 兜底。
        return when (result.kind) {
            MediaKind.VIDEO, MediaKind.AUDIO, MediaKind.PLAYLIST -> true
            MediaKind.MIXED_POST -> true // 只处理其中的视频/音频项，图片交给 gallery-dl
            MediaKind.UNSUPPORTED -> true // 通用兜底：让 yt-dlp 自己判断，失败再报原因
            MediaKind.GALLERY -> false
        }
    }

    override fun version(): String = installedVersion

    override fun checkForUpdate(): EngineVersionInfo {
        // TODO(集成点): 联网查询 yt-dlp 最新 release；失败时返回 updateAvailable=false，
        // 不要把网络异常伪装成“无更新”。版本比较用 KernelVersion.compareTo。
        return EngineVersionInfo(
            engine = EngineId.YTDLP,
            currentVersion = installedVersion,
            latestVersion = latestKnownVersion,
            updateAvailable = latestKnownVersion != null && latestKnownVersion != installedVersion,
        )
    }

    override fun probe(url: String, options: DownloadOptions): ProbeOutcome {
        // TODO(集成点): youtubedl-android 的 YoutubeDL.getInstance().getInfo(...)
        // 或执行 `yt-dlp --dump-single-json` 并解析；把 JSON 映射到 ProbeResult。
        // 错误映射：登录页/403 → NEED_LOGIN；410/404 → NOT_FOUND；
        // "yt-dlp is outdated" → KERNEL_OUTDATED；超时 → NETWORK。
        TODO("接 youtubedl-android：yt-dlp --dump-single-json 解析为 ProbeResult")
    }

    override fun download(
        task: DownloadTask,
        outputDir: String,
        options: DownloadOptions,
        listener: ProgressListener,
    ): DownloadHandle {
        // TODO(集成点): 用 buildCommandArgs(task, options) 生成参数，交给
        // youtubedl-android 执行；progress hook → listener(DownloadProgress(...))；
        // 取消 → 销毁进程并清理句柄。不要在这里自己实现断点续传。
        TODO("接 youtubedl-android：按 buildCommandArgs 执行下载并回调进度")
    }

    override fun cancel(taskId: String): Boolean {
        // TODO(集成点): 找到该 taskId 对应的执行进程/协程并中断；无在途任务返回 false。
        return false
    }

    /**
     * yt-dlp 命令参数映射（已实现，可单测；附录 A 的参数映射表）。
     * 只负责“算出参数”，不负责执行，因此不依赖运行时。
     *
     * 映射关系（逐项对照 Seal `DownloadUtil.downloadVideo`，Q-13 已闭合）：
     * - 通用：恒加 `--no-mtime`；debug 时加 `-v`。
     * - 画质：`-f <selectedFormatId>`，未选则默认最佳（不传 -f，让 yt-dlp 选）；
     *   未选 -f 且给了 [DownloadOptions.formatSorter] 时传 `-S <排序器>`。
     * - 仅音频：`-x --audio-format <audioFormat>`（默认 mp3）；
     *   [DownloadOptions.embedMetadata] 时另加 `--embed-metadata --embed-thumbnail
     *   --convert-thumbnails jpg`。
     * - 视频恒加（Seal 视频分支无条件）：`--add-metadata --no-embed-info-json
     *   --embed-chapters`。
     * - 字幕：`--write-subs --embed-subs --sub-langs <langs>`；
     *   自动字幕加 `--write-auto-subs`，不含机器翻译时加
     *   `--extractor-args youtube:skip=translated_subs`；
     *   转码只认 ass/srt/vtt/lrc（`--convert-subs <格式>`）。
     * - 封面：`--embed-thumbnail`；写缩略图文件加
     *   `--write-thumbnail --convert-thumbnails png`。
     * - 播放列表范围：`-I <range>`（如 "1-20"）。
     * - 输出模板：`-o <outputDir>/<命名模板>`，模板由 NamingTemplate 生成
     *   （不要把 yt-dlp 的 %(title)s 模板与 TideDL 命名模板混用：以 TideDL 为准）。
     * - Cookie：`--cookies <临时文件路径>`。调用方必须先经
     *   [com.tidedl.core.cookie.CookieVault.withTemporaryCookieFile]
     *   把加密档案解密导出为临时 cookies.txt，再把路径以 [cookieFilePath]
     *   传进来；只传 [DownloadOptions.cookieProfileId] 而不传
     *   [cookieFilePath] 时直接抛 [IllegalArgumentException]，绝不默认
     *   指向明文 `cacheDir/cookies.txt`（M0 风险 R2，见 cookie/ 模块）。
     * - 断点续传：yt-dlp 默认开启（.part 续传），无需额外参数。
     * - 下载器：aria2c 时 `--downloader libaria2c.so`，否则并发分片数 >1 时
     *   `--concurrent-fragments <N>`（两者互斥，aria2c 优先，与 Seal 一致）。
     * - 去重归档：`--download-archive <路径>`（只传路径；Seal 执行前的
     *   “归档已含该视频则拒绝”预查仍留在 DownloadUtil）。
     * - SponsorBlock：`--sponsorblock-remove <分类>`。
     * - 限速：仅 1..1_000_000 KB/s 时传 `-r <N>K`。
     * - 代理 / IPv4 / 文件名：`--proxy <url>`、`-4`、`--restrict-filenames`。
     *
     * 明确仍走 `DownloadUtil`、不在此映射的项（见 Q13_CLOSURE.md）：
     * `-P` 输出/临时目录与 SD 卡路径、播放列表 `--playlist-items/--no-playlist`、
     * `--download-sections` 视频片段、`--split-chapters` 章节切分、
     * `--replace-in-metadata` 改标题、音频 `--parse-metadata`、
     * 裁剪封面 `--config` 文件、归档预查、私有目录/私有模式的路径与入库分支。
     * 这些项需要 VideoInfo、文件路径或执行期上下文，纯参数映射层没有，
     * 在闭合前执行参数的唯一来源仍是 `DownloadUtil.downloadVideo`
     * ——但 Q-13 清单里的命名缺口（`-S`、并发分片、aria2c、归档、SponsorBlock）
     * 本次已全部补齐。
     */
    fun buildCommandArgs(
        task: DownloadTask,
        outputDir: String,
        outputTemplate: String,
        options: DownloadOptions = DownloadOptions(),
        /**
         * 解密后导出的临时 cookies.txt 绝对路径。
         * 由 [com.tidedl.core.cookie.CookieVault.withTemporaryCookieFile]
         * 生成并在用后删除；本函数只读路径、不碰文件、不做兜底。
         * 为 null 且 [DownloadOptions.cookieProfileId] 非空时抛异常。
         */
        cookieFilePath: String? = null,
    ): List<String> {
        val args = mutableListOf<String>()
        // Seal downloadVideo 恒加：不写文件时间。
        args += "--no-mtime"
        if (options.debug) args += "-v"
        if (options.audioOnly) {
            args += "-x"
            args += "--audio-format"
            args += options.audioFormat.ifBlank { "mp3" }
            if (options.embedMetadata) {
                args += "--embed-metadata"
                args += "--embed-thumbnail"
                args += "--convert-thumbnails"
                args += "jpg"
            }
        } else {
            if (options.selectedFormatId != null) {
                args += "-f"
                args += options.selectedFormatId
            } else if (!options.formatSorter.isNullOrBlank()) {
                // Seal applyFormatSorter：显式 -f 时不传 -S。
                args += "-S"
                args += options.formatSorter
            }
            // Seal 视频分支无条件加的三项。
            args += "--add-metadata"
            args += "--no-embed-info-json"
            args += "--embed-chapters"
        }
        if (options.subtitleLangs.isNotEmpty()) {
            args += "--write-subs"
            if (options.autoSubtitles) {
                args += "--write-auto-subs"
                if (!options.autoTranslatedSubtitles) {
                    args += "--extractor-args"
                    args += "youtube:skip=translated_subs"
                }
            }
            if (options.embedSubtitles) args += "--embed-subs"
            args += "--sub-langs"
            args += options.subtitleLangs.joinToString(",")
            if (options.convertSubtitleFormat in setOf("ass", "srt", "vtt", "lrc")) {
                args += "--convert-subs"
                args += options.convertSubtitleFormat!!
            }
        }
        if (options.embedThumbnail && !(options.audioOnly && options.embedMetadata)) {
            args += "--embed-thumbnail"
        }
        if (options.writeThumbnail) {
            args += "--write-thumbnail"
            args += "--convert-thumbnails"
            args += "png"
        }
        if (options.playlistRange != null) {
            args += "-I"
            args += options.playlistRange
        }
        if (options.cookieProfileId != null) {
            // M1（R2）：--cookies 只接受调用方经 CookieVault 解密导出后的
            // 临时文件路径。没有路径就抛异常、拒绝生成命令——绝不在参数里拼
            // 账号密码，也绝不默认指向明文 cacheDir/cookies.txt 或占位符。
            // 正确用法：CookieVault.withTemporaryCookieFile(siteKey, writer) { path ->
            //     buildCommandArgs(task, outputDir, template, options, cookieFilePath = path)
            // }，临时文件在 withTemporaryCookieFile 返回后即被删除。
            val path = cookieFilePath
                ?: throw IllegalArgumentException(
                    "cookieProfileId=${options.cookieProfileId} 必须先经 CookieVault 解密导出" +
                        "临时 cookies.txt 再传入 cookieFilePath；禁止默认使用明文 cookies.txt"
                )
            require(path.isNotBlank()) { "cookieFilePath 不能为空" }
            args += "--cookies"
            args += path
        }
        // --- Q-13：下载器 / 归档 / SponsorBlock / 限速 / 代理 / 网络 ---
        if (options.restrictFilenames) args += "--restrict-filenames"
        if (!options.proxyUrl.isNullOrBlank()) {
            args += "--proxy"
            args += options.proxyUrl
        }
        if (options.forceIpv4) args += "-4"
        val rate = options.maxDownloadRateKbps
        if (rate != null && rate in 1..1_000_000) {
            args += "-r"
            args += "${rate}K"
        }
        if (options.useAria2c) {
            // Seal 规则：aria2c 优先，并发分片此时不传。
            args += "--downloader"
            args += "libaria2c.so"
        } else if ((options.concurrentFragments ?: 0) > 1) {
            args += "--concurrent-fragments"
            args += options.concurrentFragments.toString()
        }
        if (!options.sponsorBlockCategories.isNullOrBlank()) {
            args += "--sponsorblock-remove"
            args += options.sponsorBlockCategories
        }
        if (!options.downloadArchiveFilePath.isNullOrBlank()) {
            args += "--download-archive"
            args += options.downloadArchiveFilePath
        }
        args += "-o"
        args += "$outputDir/$outputTemplate"
        args += options.customArgs
        args += task.sourceUrl
        return args
    }
}
