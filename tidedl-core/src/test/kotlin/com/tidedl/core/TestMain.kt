package com.tidedl.core

import com.tidedl.core.backup.Batch1bPolicyTest
import com.tidedl.core.integration.SealShellBridgeTest
import com.tidedl.core.cookie.CookieStoreTest
import com.tidedl.core.engine.EngineArgsTest
import com.tidedl.core.engine.YoutubeFailureTest
import com.tidedl.core.frame.FrameExportPolicyTest
import com.tidedl.core.image.ImageDownloaderTest
import com.tidedl.core.image.GallerySitePolicyTest
import com.tidedl.core.image.ImageEntryPolicyTest
import com.tidedl.core.image.NativeImageExtractorTest
import com.tidedl.core.naming.FilenameBudgetTest
import com.tidedl.core.naming.NamingTemplateTest
import com.tidedl.core.preview.PreviewModelTest
import com.tidedl.core.probe.ProbeCacheTest
import com.tidedl.core.queue.BackupMigrationTest
import com.tidedl.core.queue.Batch2PolicyTest
import com.tidedl.core.queue.Batch2bPolicyTest
import com.tidedl.core.queue.Batch3PolicyTest
import com.tidedl.core.queue.DownloadGuardsTest
import com.tidedl.core.queue.BackupRestoreGateTest
import com.tidedl.core.queue.RoomSchemaTest
import com.tidedl.core.queue.StateMappingTest
import com.tidedl.core.queue.TaskIdMapTest
import com.tidedl.core.queue.TaskStateMachineTest
import com.tidedl.core.router.LinkRouterTest
import com.tidedl.core.update.KernelUpdaterTest
import kotlin.system.exitProcess

/**
 * 测试总入口（无框架）：汇总全部测试套件，打印结果，失败时退出码非零。
 * 运行方式（需 kotlinc + java，见 run_tests.sh）：
 *   ./run_tests.sh
 * 本机（无 kotlinc/java 的 VM）无法执行，见 README.md § "验证"。
 */
fun main() {
    val reports = listOf(
        LinkRouterTest.runAll(),
        NamingTemplateTest.runAll(),
        FilenameBudgetTest.runAll(),
        TaskStateMachineTest.runAll(),
        StateMappingTest.runAll(),
        TaskIdMapTest.runAll(),
        RoomSchemaTest.runAll(),
        BackupRestoreGateTest.runAll(),
        BackupMigrationTest.runAll(),
        EngineArgsTest.runAll(),
        KernelUpdaterTest.runAll(),
        CookieStoreTest.runAll(),
        NativeImageExtractorTest.runAll(),
        PreviewModelTest.runAll(),
        SealShellBridgeTest.runAll(),
        ImageDownloaderTest.runAll(),
        ImageEntryPolicyTest.runAll(),
        ProbeCacheTest.runAll(),
        DownloadGuardsTest.runAll(),
        Batch1bPolicyTest.runAll(),
        Batch2PolicyTest.runAll(),
        Batch2bPolicyTest.runAll(),
        Batch3PolicyTest.runAll(),
        YoutubeFailureTest.runAll(),
        FrameExportPolicyTest.runAll(),
        GallerySitePolicyTest.runAll(),
    )
    var totalPassed = 0
    var totalFailed = 0
    for (report in reports) {
        totalPassed += report.passed
        totalFailed += report.failures.size
        val status = if (report.failures.isEmpty()) "PASS" else "FAIL"
        println("[$status] ${report.suite}: ${report.passed}/${report.total} 通过")
        report.failures.forEach { println("    ✗ $it") }
    }
    // 附带打印命名示例，便于人工核对默认模板。
    println()
    println("命名示例：")
    com.tidedl.core.naming.NamingTemplate.examples()
        .forEach { (label, path) -> println("  $label → $path") }
    println()
    println("总计：$totalPassed 通过，$totalFailed 失败")
    if (totalFailed > 0) exitProcess(1)
}
