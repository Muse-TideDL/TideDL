package com.tidedl.app.tidedl

import android.content.Context
import android.util.Log
import com.tidedl.core.cookie.CookieVault
import java.io.File
import java.io.RandomAccessFile

private const val TAG = "TideDlCookieFiles"

/**
 * Vault Cookie 的临时文件租借：给 yt-dlp 的 `--cookies` 用。
 *
 * 为什么不用 `CookieVault.withTemporaryCookieFile` 的 block 形式：
 * DownloadUtil 是“先组装请求、再执行”，临时文件必须在组装与执行
 * 之间一直存在，block 包不住“组装 → 执行”两段；所以这里用
 * 手动租借（lease / release），调用方（DownloadUtil）在 try/finally
 * 里保证释放。文件本身仍由 vault 解密导出，与 withTemporaryCookieFile
 * 同款内容；release 时按文件实际长度覆写一次再删，不留明文。
 *
 * 固定名 `cookies.txt` 的明文常驻文件已废弃（R2 禁令）：这里只写
 * cacheDir 下的临时文件。alpha.14：文件名用 [File.createTempFile]
 * 原子生成（旧实现 `Random.nextInt(1_000_000)` 拼名再 writeText，
 * 并发租借撞名时会互相覆盖、把 A 站的 Cookie 喂给 B 站的请求，
 * 且 release 固定覆写 256 字节，长于 256 字节的明文尾部残留）。
 */
class TideDlCookieFiles(
    private val context: Context,
    private val vault: CookieVault,
) {
    /**
     * 为站点租借一条临时 cookies.txt；无可用档案返回 null
     * （调用方按“未登录”处理，不静默生成空文件）。
     */
    fun lease(siteKey: String): String? {
        if (!vault.hasUsableCookies(siteKey)) return null
        val content = runCatching { vault.exportNetscape(siteKey) }.getOrNull()
            ?: return null
        // createTempFile 原子占名：并发租借永不撞名、永不覆盖他人文件。
        val file = runCatching {
            File.createTempFile(COOKIE_FILE_PREFIX, COOKIE_FILE_SUFFIX, context.cacheDir)
        }.getOrElse {
            Log.w(TAG, "创建临时 Cookie 文件失败（站点=$siteKey）", it)
            return null
        }
        runCatching { file.writeText(content) }.onFailure {
            Log.w(TAG, "写入临时 Cookie 文件失败（站点=$siteKey）", it)
            release(file.absolutePath)
            return null
        }
        Log.d(TAG, "租借临时 Cookie 文件（站点=$siteKey）：${file.name}")
        return file.absolutePath
    }

    /** 归还（删除）临时文件；先按实际长度覆写再删，不留明文尾巴。 */
    fun release(path: String) {
        runCatching {
            val file = File(path)
            if (file.exists()) {
                overwriteAndDelete(file)
            }
        }.onFailure { Log.w(TAG, "临时 Cookie 文件删除失败：$path（已尽力覆写）") }
    }

    companion object {
        const val COOKIE_FILE_PREFIX = "tidedl-cookies-"
        const val COOKIE_FILE_SUFFIX = ".txt"

        /**
         * 启动清扫：删除 cacheDir 下残留的临时 Cookie 明文文件
         * （上次进程被杀/崩溃时 lease 未 release 的遗留，明文红线）。
         *
         * 调用时机约束：只能在进程启动、任何任务开始租借之前调用
         * （App.onCreate 里 adapter.start() 之前）。此时本进程还没有
         * 在用的租借文件，删到的必然是上次进程的残留，不会误删在用文件。
         * 返回清掉的文件数（供日志）。
         */
        fun sweepStaleCookieFiles(cacheDir: File): Int {
            var removed = 0
            runCatching {
                cacheDir.listFiles { file ->
                    file.isFile &&
                        file.name.startsWith(COOKIE_FILE_PREFIX) &&
                        file.name.endsWith(COOKIE_FILE_SUFFIX)
                }?.forEach { file ->
                    if (runCatching { overwriteAndDelete(file) }.isSuccess) removed++
                }
            }.onFailure { Log.w(TAG, "启动清扫临时 Cookie 文件失败", it) }
            if (removed > 0) {
                Log.i(TAG, "启动清扫：删除 $removed 个残留临时 Cookie 文件")
            }
            return removed
        }

        /** 按文件实际长度覆写随机字节并 fsync，再删除。 */
        private fun overwriteAndDelete(file: File) {
            val length = file.length()
            if (length > 0L) {
                RandomAccessFile(file, "rw").use { raf ->
                    val buffer = ByteArray(8192)
                    var remaining = length
                    raf.seek(0)
                    while (remaining > 0) {
                        kotlin.random.Random.nextBytes(buffer)
                        val chunk = minOf(remaining, buffer.size.toLong()).toInt()
                        raf.write(buffer, 0, chunk)
                        remaining -= chunk
                    }
                    raf.fd.sync()
                }
            }
            file.delete()
        }
    }
}
