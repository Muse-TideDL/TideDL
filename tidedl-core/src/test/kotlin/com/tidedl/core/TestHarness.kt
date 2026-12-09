package com.tidedl.core

/**
 * 最小测试脚手架：本模块不用 JUnit（保持纯 Kotlin + 标准库、零依赖），
 * 每个测试文件提供一个 `runXxxTests(): TestReport`，由 TestMain 汇总执行。
 * 断言失败时不抛异常中断，而是记入 failures，最后统一打印并返回非零退出码，
 * 这样一次运行能看到全部失败用例。
 */
data class TestReport(val suite: String, val passed: Int, val failures: List<String>) {
    val total: Int get() = passed + failures.size
}

class TestHarness(val suite: String) {
    private val failures = mutableListOf<String>()
    var passed: Int = 0
        private set

    fun check(name: String, condition: Boolean) {
        if (condition) {
            passed++
        } else {
            failures += "$suite: $name —— 期望为真，实际为假"
        }
    }

    fun eq(name: String, expected: Any?, actual: Any?) {
        if (expected == actual) {
            passed++
        } else {
            failures += "$suite: $name —— 期望 <$expected>，实际 <$actual>"
        }
    }

    fun report(): TestReport = TestReport(suite, passed, failures.toList())
}
