package com.tidedl.core.queue

import com.tidedl.core.engine.EngineId
import com.tidedl.core.router.MediaKind

/**
 * 统一任务队列数据模型（计划书第 4 章 P0“任务队列”、第 6 章“Room 任务库”）。
 *
 * 一个 [DownloadTask] = 用户在预览页确认后的一次下载委托。
 * 双引擎共用同一张表：yt-dlp 任务与 gallery-dl 任务只是 [engine] 不同，
 * 队列、历史、文件库看到的都是同一种任务。
 *
 * 与上游 Seal 的区别（设计参考，未复制源码）：
 * - Seal 的 Task 以“链接 + 偏好设置”拼 id，且状态放在内存的
 *   DownloadState 密封类里；TideDL 把状态、进度、断点、重试次数
 *   全部持久化到任务实体里，杀进程后可恢复（P0 验收点）。
 * - 混合帖子拆分出的子任务用 [groupId] 归组，用 [parentTaskId] 指回父任务。
 *
 * Room 集成见 [TaskStore]：本实体在接入 Room 时加 @Entity，
 * 字段名即列名，[id] 为主键。
 */
enum class TaskStatus {
    QUEUED,      // 已入队，等待调度
    DOWNLOADING, // 正在下载（进程内存中有在途执行）
    PAUSED,      // 用户暂停（可继续）
    FAILED,      // 失败（可重试，见 retryCount/maxRetries）
    COMPLETED,   // 完成（终态）
    CANCELLED,   // 用户取消（终态）
    ;
    val isTerminal: Boolean get() = this == COMPLETED || this == CANCELLED
    val isActive: Boolean get() = this == QUEUED || this == DOWNLOADING
}

data class DownloadTask(
    /** 主键。生成规则见 [generateId]：时间 + 随机，避免链接相同导致冲突。 */
    val id: String,
    /** 用户粘贴的原始链接（归一化前的原样，供展示与去重判断）。 */
    val sourceUrl: String,
    /** 归一化后的链接（LinkRouter 输出，供引擎执行）。 */
    val normalizedUrl: String,
    /** 执行引擎。混合帖子拆分后，子任务各有自己的引擎。 */
    val engine: EngineId,
    /** 媒体分类：VIDEO / AUDIO / GALLERY / MIXED_POST / PLAYLIST。 */
    val type: MediaKind,
    /** 站点 ID（Site.id），如 "youtube"；未知站为 null。 */
    val siteId: String? = null,
    val title: String? = null,
    val author: String? = null,
    /** 封面 URL（仅展示用，不下载入库时再取原图）。 */
    val thumbnailUrl: String? = null,
    /** 帖子/视频 ID（如 BV 号），用于归档去重与图集目录名。 */
    val postId: String? = null,
    /** 选中的格式 ID（如 "137+140"）；null = 引擎默认最佳。 */
    val selectedFormatId: String? = null,
    /** 画质标签（如 "1080p"），用于命名模板的 {quality}。 */
    val qualityLabel: String? = null,
    val status: TaskStatus = TaskStatus.QUEUED,
    /** 0.0~1.0；未知总大小时保持上次值，UI 显示不定进度。 */
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    /** 预估总大小；null = 未知。图集任务可用“项数”估算，见 mediaItemCount。 */
    val totalBytes: Long? = null,
    /** 已选媒体项数（图集/混合帖子）；单视频为 1。 */
    val mediaItemCount: Int = 1,
    /** 本任务要下载的媒体项 ID（probe 的 MediaItem.id 列表）；空 = 全部。 */
    val mediaItemIds: List<String> = emptyList(),
    /** 已重试次数；达到 [maxRetries] 后不再自动重试，等用户手动重试。 */
    val retryCount: Int = 0,
    val maxRetries: Int = 3,
    /** 断点信息：引擎的临时文件路径（yt-dlp 的 .part），续传时交给引擎。 */
    val tempFilePath: String? = null,
    /** 完成后的最终文件路径（图集任务为目录路径）；完成前为 null。 */
    val outputPath: String? = null,
    /** 失败原因（人类可读）与错误码（EngineError.code 的名字），供重试判断。 */
    val errorMessage: String? = null,
    val errorCode: String? = null,
    /** 混合帖子拆分的组 ID；非子任务时为 null（此时用自身 id 作组 ID）。 */
    val groupId: String? = null,
    /** 子任务指回父任务的 id；非子任务为 null。 */
    val parentTaskId: String? = null,
    /** Cookie 档案 ID（按站点隔离的登录态）；无登录内容为 null。 */
    val cookieProfileId: String? = null,
    /**
     * 是否已有探查信息（ReadyWithInfo 的“已有信息”标记，M1_INTEGRATION §4 缺口 2）。
     * 仅当任务从 ReadyWithInfo 恢复/迁移而来时为 true；适配器据此决定是直接
     * 下载还是重跑一次 fetchInfo。标记丢失的后果只是多一次探查，不是错误。
     */
    val hasInfo: Boolean = false,
    /**
     * 播放列表条目在原列表中的索引（`Task.TypeInfo.Playlist` 的 index）。
     * 仅 PLAYLIST 类型任务有值；恢复/重启时据此重建 Seal Task，否则
     * 播放列表子任务在进程被杀后无法正确恢复（只能重下整个列表或首项）。
     */
    val playlistIndex: Int? = null,
    /**
     * 第九轮每任务覆盖（改名/播放列表批量编辑）：只影响该任务，
     * 不写全局偏好；暂停/继续/重启重建 Seal Task 时按此恢复，
     * 否则重建只读全局偏好会把改名与批量设置丢掉（且偏好哈希
     * 变化导致 seal id 变化、id 映射冲突）。null = 沿用全局偏好。
     * - customFileStem：改名后的文件名主干（已清理/截断，见 RenamePolicy）。
     * - outputTemplateOverride：批量模板（子目录/序号前缀）。
     * - videoResolutionCode/audioQualityCode：现有偏好代码体系。
     * - extractAudioOverride：播放列表批量改类型（type 仍为 PLAYLIST）。
     * - playlistSubdirOverride：播放列表名子目录开关。
     */
    val customFileStem: String? = null,
    val outputTemplateOverride: String? = null,
    val videoResolutionCode: Int? = null,
    val audioQualityCode: Int? = null,
    val extractAudioOverride: Boolean? = null,
    val playlistSubdirOverride: Boolean? = null,
    /**
     * 第十轮定时/裁剪（DB v3 新增列，全部可空，旧任务行为不变）：
     * - scheduledAtMillis：定时开始时刻；null/已到期 = 立即。调度泵
     *   只放行到期任务，WorkManager 到点唤醒（见 SchedulePolicy）。
     * - clipSections：裁剪区间编码（ClipPolicy.encode），暂停/重启
     *   重建时恢复为 preferences.videoClips。
     * - clipPrecise：精确裁剪（--force-keyframes-at-cuts 重编码）。
     */
    val scheduledAtMillis: Long? = null,
    val clipSections: String? = null,
    val clipPrecise: Boolean? = null,
    /**
     * 第十一轮字幕烧录（DB v4 新增列，可空）：true = 下载后把所选
     * 语言字幕烧进画面（硬字幕，重编码）。暂停/重启重建时恢复，
     * 口径同 clipPrecise；null/false = 不烧录，行为不变。
     */
    val burnSubtitle: Boolean? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
) {
    companion object {
        private var counter = 0

        /**
         * 生成任务 ID。纯 Kotlin，不依赖 UUID（避免 java.util.UUID 绑定 JVM；
         * 接入 Android 后可换成 UUID.randomUUID()，格式不强制）。
         * 格式：`task_<millis>_<counter>_<random>`，全局唯一即可，不含隐私信息。
         */
        fun generateId(): String {
            val random = (kotlin.random.Random.nextInt(1_000_000)).toString().padStart(6, '0')
            return "task_${System.currentTimeMillis()}_${counter++}_$random"
        }

        /** 新建任务的快捷构造：路由结果 + 预览标题直接入队。 */
        fun newQueued(
            sourceUrl: String,
            normalizedUrl: String,
            engine: EngineId,
            type: MediaKind,
            siteId: String? = null,
            title: String? = null,
            author: String? = null,
            thumbnailUrl: String? = null,
            postId: String? = null,
            selectedFormatId: String? = null,
            qualityLabel: String? = null,
        ): DownloadTask = DownloadTask(
            id = generateId(),
            sourceUrl = sourceUrl,
            normalizedUrl = normalizedUrl,
            engine = engine,
            type = type,
            siteId = siteId,
            title = title,
            author = author,
            thumbnailUrl = thumbnailUrl,
            postId = postId,
            selectedFormatId = selectedFormatId,
            qualityLabel = qualityLabel,
        )
    }

    /** 供调度器/状态机使用的带时间戳的状态迁移（状态校验见 TaskStateMachine）。 */
    fun withStatus(newStatus: TaskStatus, nowMillis: Long = System.currentTimeMillis()): DownloadTask =
        copy(status = newStatus, updatedAtMillis = nowMillis)

    /** 是否还有自动重试额度。 */
    val canAutoRetry: Boolean get() = retryCount < maxRetries
}
