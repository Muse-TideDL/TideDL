package com.tidedl.core.update

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.EngineId

/** 内核版本比较 + 更新/回滚状态流转测试（不碰网络与文件系统）。 */
object KernelUpdaterTest {

    fun runAll(): TestReport {
        val h = TestHarness("KernelUpdaterTest")

        // 版本比较：yt-dlp 日期版与 gallery-dl 语义版都走同一比较器。
        h.check("日期版新 > 旧", KernelVersion("2026.12.01") > KernelVersion("2025.01.01"))
        h.check("语义版 1.28.0 > 1.27.3", KernelVersion("1.28.0") > KernelVersion("1.27.3"))
        h.check("1.2 与 1.2.0 比较相等（补零比较）", KernelVersion("1.2").compareTo(KernelVersion("1.2.0")) == 0)
        h.check("同版本相等", KernelVersion("2026.12.01") == KernelVersion("2026.12.01"))

        // 更新流程：check → download → apply → rollback → 再回滚无备份。
        val updater = LocalKernelUpdater(
            engine = EngineId.YTDLP,
            initialVersion = KernelVersion("2025.01.01"),
        )
        val noLatest = updater.checkUpdate()
        h.eq("查不到最新版时 updateAvailable=false", false, noLatest.updateAvailable)
        h.check("查不到最新版时有 checkError", noLatest.checkError != null)

        updater.setLatestKnown(KernelVersion("2026.12.01"))
        val hasUpdate = updater.checkUpdate()
        h.eq("有新版时 updateAvailable=true", true, hasUpdate.updateAvailable)
        h.eq("最新版读回", KernelVersion("2026.12.01"), hasUpdate.latestVersion)

        // 未下载就应用 → 失败，且当前版本不动。
        val applyTooEarly = updater.applyUpdate(KernelVersion("2026.12.01"))
        h.check("未下载就应用应失败", applyTooEarly is UpdateResult.Failure)
        h.eq("失败后版本不动", KernelVersion("2025.01.01"), updater.currentVersion())

        // 正常流程：下载 → 应用 → 版本前进 → 回滚 → 版本回退。
        val downloaded = updater.downloadUpdate(KernelVersion("2026.12.01"))
        h.check("下载成功", downloaded is UpdateResult.Success)
        val applied = updater.applyUpdate(KernelVersion("2026.12.01"))
        h.check("应用成功", applied is UpdateResult.Success)
        h.eq("应用后版本前进", KernelVersion("2026.12.01"), updater.currentVersion())
        val rolledBack = updater.rollback()
        h.check("回滚成功", rolledBack is RollbackResult.Success)
        h.eq("回滚后版本回退", KernelVersion("2025.01.01"), updater.currentVersion())
        val rollbackAgain = updater.rollback()
        h.check("无备份时回滚报 NothingToRollback", rollbackAgain is RollbackResult.NothingToRollback)

        // gallery-dl 独立管理版本，与 yt-dlp 互不干扰。
        val galleryUpdater = LocalKernelUpdater(
            engine = EngineId.GALLERYDL,
            initialVersion = KernelVersion("1.27.0"),
        )
        galleryUpdater.setLatestKnown(KernelVersion("1.28.0"))
        h.eq("gallery-dl 也有独立更新", true, galleryUpdater.checkUpdate().updateAvailable)
        h.eq("yt-dlp 版本不受 gallery-dl 影响", KernelVersion("2025.01.01"), updater.currentVersion())
        return h.report()
    }
}
