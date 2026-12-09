package com.tidedl.core.engine

import com.tidedl.core.queue.DownloadTask

/**
 * gallery-dl 引擎骨架（图片引擎，计划书第 3、6 章）——M1 延期到 M2，只留接口骨架。
 *
 * 决策依据（M0_GALLERYDL.md §0 / §7）：gallery-dl 是 GPL-2.0-only，与
 * TideDL 的 GPL-3.0 存在组合分发冲突（须先拿到许可证书面结论）；且
 * youtubedl-android 不暴露通用 Python 执行入口，接入需要 fork + 自研
 * 更新器 + 进度通道。M1 的图片能力由原生图片提取器覆盖（见 NativeImageEngine），
 * 本引擎在 M1 不得接通真实 gallery-dl、不声称支持任何链接。
 *
 * M2 重返 gallery-dl 的三道门槛（许可证书面结论 / fork 原型通过 /
 * 自研更新器通过）全部满足后，才可按下面的真实调用链实现：
 * 1. gallery-dl 是 Python 程序，与 yt-dlp 共用同一个 Android Python 运行时
 *    打包（计划书第 6 章“本地 Python 双引擎”）。M0 阶段必须先在真机验证
 *    “gallery-dl 能在该 Python 运行时里跑起来”，再谈功能——这是本引擎
 *    最大的不确定点，不要跳过验证直接写 UI。
 * 2. probe：`gallery-dl --dump-json <url>`，解析出图片清单（原图 URL、
 *    分辨率、作者、帖子 ID）；原图优先，预览标注分辨率，避免缩略图误存。
 * 3. download：按 [buildCommandArgs] 执行；去重靠 gallery-dl 自身的
 *    archive（下载归档）+ TideDL 的已下载 ID 表，不要重复下已存原图。
 * 4. 动图 / ugoira（Pixiv）：gallery-dl 会下发 zip + 帧信息，后处理
 *    （转 webm/gif）属于 P1，不在本骨架承诺范围内。
 *
 * 已实现且可单测的部分：[buildCommandArgs]（M2 的参数映射，提前保留）。
 * 未实现的部分明确抛 [NotImplementedError]，不返回假数据。
 * [supports] 在 M1 一律返回 false：M1 的图集路由由 M1GallerySupport
 * 判定（支持 → 原生图片提取器；延期站点 → “该站点图集将于 M2 支持”）。
 */
class GalleryDlEngine(
    private val installedVersion: String = "not installed",
    private val latestKnownVersion: String? = null,
) : Engine {

    override val id: EngineId = EngineId.GALLERYDL
    override val displayName: String = "gallery-dl"

    override fun supports(url: String): Boolean {
        // M1：gallery-dl 未接入（M0_GALLERYDL.md §0 决策），不声称支持任何链接。
        // 图集能力由 NativeImageEngine 提供，延期站点由 M1GallerySupport 提示。
        return false
    }

    override fun version(): String = installedVersion

    override fun checkForUpdate(): EngineVersionInfo {
        // TODO(集成点): 联网查询 gallery-dl 最新 release；失败返回 updateAvailable=false。
        return EngineVersionInfo(
            engine = EngineId.GALLERYDL,
            currentVersion = installedVersion,
            latestVersion = latestKnownVersion,
            updateAvailable = latestKnownVersion != null && latestKnownVersion != installedVersion,
        )
    }

    override fun probe(url: String, options: DownloadOptions): ProbeOutcome {
        // TODO(集成点): 在 Python 运行时里执行 `gallery-dl --dump-json <url>`，
        // 解析 JSON → ProbeResult(mediaItems=图片清单，isOriginalQuality=true
        // 当且仅当拿到原图字段）。需登录的站（Pixiv 等）→ NEED_LOGIN。
        TODO("接 Python 运行时：gallery-dl --dump-json 解析为 ProbeResult")
    }

    override fun download(
        task: DownloadTask,
        outputDir: String,
        options: DownloadOptions,
        listener: ProgressListener,
    ): DownloadHandle {
        // TODO(集成点): 用 buildCommandArgs(task, options) 执行 gallery-dl；
        // gallery-dl 本身进度输出较弱，进度可按“已完成项数/总项数”估算，
        // 在 listener 里用 downloadedBytes=已完成项数、totalBytes=总项数表达，
        // 并在 stateText 里注明 "3/12 张"。不要伪造字节级进度。
        TODO("接 Python 运行时：按 buildCommandArgs 执行图集下载")
    }

    override fun cancel(taskId: String): Boolean {
        // TODO(集成点): 中断该 taskId 对应的 gallery-dl 进程；无在途任务返回 false。
        return false
    }

    /**
     * gallery-dl 命令参数映射（已实现，可单测）。
     *
     * 映射关系：
     * - 输出目录：`-d <outputDir>`；文件命名由 gallery-dl 的 `-f` 模板或
     *   TideDL 命名模板生成——以 TideDL 模板为准，见 NamingTemplate。
     * - 范围选择：`--range <range>`（如 "1-20"，对应播放列表/作者主页范围选择）。
     * - 去重归档：`--download-archive <archiveFile>`，跳过已下载项。
     * - 原图：gallery-dl 默认取原图；不要加任何降质参数。
     * - Cookie：`--cookies <file>`，与 yt-dlp 引擎同款 Cookie 存储，
     *   按站点隔离、加密存储（计划书第 4 章 P1）。
     */
    fun buildCommandArgs(
        task: DownloadTask,
        outputDir: String,
        outputTemplate: String,
        archiveFile: String? = null,
        options: DownloadOptions = DownloadOptions(),
    ): List<String> {
        val args = mutableListOf<String>()
        args += "-d"
        args += outputDir
        if (options.playlistRange != null) {
            args += "--range"
            args += options.playlistRange
        }
        if (archiveFile != null) {
            args += "--download-archive"
            args += archiveFile
        }
        if (options.cookieProfileId != null) {
            // TODO(集成点): 同 YtDlpEngine，取加密存储的 Cookie 文件路径。
            args += "--cookies"
            args += "<cookie-file-for:${options.cookieProfileId}>"
        }
        args += "-f"
        args += outputTemplate
        args += options.customArgs
        args += task.sourceUrl
        return args
    }
}
