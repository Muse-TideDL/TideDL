package com.tidedl.core.queue

/**
 * 队列滑动/按钮动作口径（第九轮，借鉴 YTDLnis 队列设计思路自研）。
 *
 * 下载列表只有一套状态：Room [TaskStatus] 是事实来源，卡片按钮与
 * 滑动手势都按这里的口径决定动作，不各自发明：
 * - 右滑（StartToEnd）：暂停 ↔ 继续，按状态切换；失败任务右滑重试；
 *   已完成/已取消无右滑动作。
 * - 左滑（EndToStart）：删除（进行中/排队中删除 = 先停执行再删行，
 *   必须确认防误触；暂停/失败/终态删除也走确认，见 UI 层）。
 * - 暂停不占并发名额、排队中可暂停：状态机与调度器保证
 *   （QUEUED/DOWNLOADING → PAUSED，takeNext 只取 QUEUED），
 *   这里只给 UI 判定，语义测试在 Batch2PolicyTest。
 */
object QueueActionPolicy {

    enum class SwipeAction { PAUSE, RESUME, RETRY, DELETE, NONE }

    /** 右滑动作：下载中/排队中暂停，已暂停继续，失败重试，其余无。 */
    fun startToEndAction(status: TaskStatus): SwipeAction = when (status) {
        TaskStatus.DOWNLOADING, TaskStatus.QUEUED -> SwipeAction.PAUSE
        TaskStatus.PAUSED -> SwipeAction.RESUME
        TaskStatus.FAILED -> SwipeAction.RETRY
        TaskStatus.COMPLETED, TaskStatus.CANCELLED -> SwipeAction.NONE
    }

    /** 左滑动作：任何状态都可删除任务行（不删已下载文件）。 */
    fun endToStartAction(status: TaskStatus): SwipeAction = SwipeAction.DELETE

    fun canPause(status: TaskStatus): Boolean =
        status == TaskStatus.DOWNLOADING || status == TaskStatus.QUEUED

    fun canResume(status: TaskStatus): Boolean = status == TaskStatus.PAUSED

    /**
     * 删除是否必须先确认：进行中/排队中删除会停掉执行并丢弃任务行
     * （.part 残留但任务没了，无法从队列续传），必须确认；
     * 其余状态 UI 同样弹确认（滑动防误触），这里只标强制档。
     */
    fun deleteNeedsConfirm(status: TaskStatus): Boolean =
        status == TaskStatus.DOWNLOADING || status == TaskStatus.QUEUED

    /** 暂停/继续后 Snackbar「撤销」对应的反向动作；无反向时 NONE。 */
    fun undoAction(action: SwipeAction): SwipeAction = when (action) {
        SwipeAction.PAUSE -> SwipeAction.RESUME
        SwipeAction.RESUME -> SwipeAction.PAUSE
        else -> SwipeAction.NONE
    }
}
