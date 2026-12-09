package com.tidedl.core.update

import com.tidedl.core.engine.EngineId

/**
 * 内核独立更新接口占位（计划书第 4 章 P0“内核更新”、第 7 章“站点反爬”）。
 *
 * 为什么内核要独立更新：站点规则常变，yt-dlp / gallery-dl 靠频繁发版跟进；
 * 等整包发版再修，站点失效期间用户只能干等。所以两个内核各有自己的
 * 版本、更新通道与回滚，互不干扰。
 *
 * 本文件是纯 Kotlin 的接口 + 版本比较工具 + 内存骨架实现。
 * 真正的下载/替换逻辑在 TODO 里，接入 Seal 壳时实现（见各 TODO）。
 */

/** 内核版本：yt-dlp 用日期版（2026.12.01），gallery-dl 用语义版（1.28.0）。 */
data class KernelVersion(val raw: String) : Comparable<KernelVersion> {
    /** 按 "." 切分的数字段；非数字段按 0 处理，长度不足补 0。 */
    val parts: List<Int> = raw.trim().split(".", "-", "_")
        .map { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }

    override fun compareTo(other: KernelVersion): Int {
        val maxLen = maxOf(parts.size, other.parts.size)
        for (i in 0 until maxLen) {
            val a = parts.getOrElse(i) { 0 }
            val b = other.parts.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    override fun toString(): String = raw
}

/** 更新通道：稳定版默认；测试版给愿意尝鲜的用户（设置页开关）。 */
enum class UpdateChannel { STABLE, BETA }

/** checkUpdate 的结果。 */
data class UpdateCheckResult(
    val engine: EngineId,
    val currentVersion: KernelVersion,
    val latestVersion: KernelVersion?,
    val channel: UpdateChannel,
    /** latestVersion 为 null（查不到）时为 false，不要谎报“无更新”。 */
    val updateAvailable: Boolean,
    /** 检查失败时的原因（如网络问题），成功时为 null。 */
    val checkError: String? = null,
)

/** 更新下载进度（0.0~1.0；未知大小时为 null）。 */
data class UpdateDownloadProgress(
    val engine: EngineId,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val fraction: Float?,
)

sealed interface UpdateResult {
    data class Success(val engine: EngineId, val newVersion: KernelVersion) : UpdateResult
    data class Failure(val engine: EngineId, val reason: String) : UpdateResult
}

sealed interface RollbackResult {
    data class Success(val engine: EngineId, val restoredVersion: KernelVersion) : RollbackResult
    data class Failure(val engine: EngineId, val reason: String) : RollbackResult
    /** 没有可回滚的旧版本（首次安装即失败时）。 */
    data class NothingToRollback(val engine: EngineId) : RollbackResult
}

/**
 * 内核更新器接口。两个内核共用同一接口，各自独立管理版本与备份。
 *
 * 约定：
 * - [checkUpdate] 只查询，不下载；失败时 updateAvailable=false + checkError。
 * - [downloadUpdate] 下载新版到临时位置，不立即替换；成功后调 [applyUpdate]。
 * - [applyUpdate] 替换前先备份当前版；替换失败自动回滚并返回 Failure。
 * - [rollback] 手动回滚到备份的上一版；无备份时返回 NothingToRollback。
 * - 更新后自动重试一次失败任务（计划书第 7 章）由调用方触发，不归本接口管。
 */
interface KernelUpdater {
    val engine: EngineId
    fun currentVersion(): KernelVersion
    fun checkUpdate(channel: UpdateChannel = UpdateChannel.STABLE): UpdateCheckResult
    fun downloadUpdate(
        version: KernelVersion,
        onProgress: (UpdateDownloadProgress) -> Unit = {},
    ): UpdateResult

    fun applyUpdate(version: KernelVersion): UpdateResult
    fun rollback(): RollbackResult
}

/**
 * 内存骨架实现：版本状态可跑通（check/download/apply/rollback 的状态流转），
 * 真正的网络下载与文件替换留 TODO。供测试与 M0 验证用。
 *
 * TODO(集成点)：
 * - yt-dlp：复用 Seal 的 YtdlpUpdater 思路——下载官方 release 的
 *   yt-dlp 包，替换 youtubedl-android 的内置文件，替换前备份旧文件
 *   到 <filesDir>/kernel-backup/yt-dlp.<旧版本>。
 * - gallery-dl：同运行时内的 `pip install --upgrade gallery-dl`
 *   或替换 wheel；备份 site-packages 里的旧版目录。
 * - 下载必须校验（sha256 / 签名其一），不要无校验替换可执行代码。
 * - 更新失败回滚后，把失败版本记入“跳过列表”，避免启动时反复重试同一版。
 */
class LocalKernelUpdater(
    override val engine: EngineId,
    initialVersion: KernelVersion,
    /** 供测试注入的“远端最新版”；真实实现联网查询。 */
    private var latestKnownVersion: KernelVersion? = null,
    private var channel: UpdateChannel = UpdateChannel.STABLE,
) : KernelUpdater {

    private var current: KernelVersion = initialVersion
    private var backup: KernelVersion? = null
    private var staged: KernelVersion? = null

    fun setLatestKnown(version: KernelVersion?) {
        latestKnownVersion = version
    }

    override fun currentVersion(): KernelVersion = current

    override fun checkUpdate(channel: UpdateChannel): UpdateCheckResult {
        this.channel = channel
        val latest = latestKnownVersion
        return UpdateCheckResult(
            engine = engine,
            currentVersion = current,
            latestVersion = latest,
            channel = channel,
            updateAvailable = latest != null && latest > current,
            checkError = if (latest == null) "未能查询到最新版本（网络或上游不可用）" else null,
        )
    }

    override fun downloadUpdate(
        version: KernelVersion,
        onProgress: (UpdateDownloadProgress) -> Unit,
    ): UpdateResult {
        // TODO(集成点): 下载新版内核包到临时文件，校验 sha256/签名，
        // 按 onProgress 回调进度；下载失败返回 Failure，不动现用版本。
        // 这里只做状态记录，模拟一次“已下载待应用”。
        onProgress(UpdateDownloadProgress(engine, 0L, 1L, 0f))
        staged = version
        onProgress(UpdateDownloadProgress(engine, 1L, 1L, 1f))
        return UpdateResult.Success(engine, version)
    }

    override fun applyUpdate(version: KernelVersion): UpdateResult {
        if (staged != version) {
            return UpdateResult.Failure(engine, "请先调用 downloadUpdate 下载 $version 再应用。")
        }
        // TODO(集成点): 备份当前版 → 替换文件 → 校验新版能启动
        // （如 `yt-dlp --version` 能输出）；任一步失败则恢复备份并返回 Failure。
        backup = current
        current = version
        staged = null
        return UpdateResult.Success(engine, version)
    }

    override fun rollback(): RollbackResult {
        val previous = backup
            ?: return RollbackResult.NothingToRollback(engine)
        // TODO(集成点): 用备份文件恢复上一版，并校验其能启动。
        current = previous
        backup = null
        return RollbackResult.Success(engine, previous)
    }
}
