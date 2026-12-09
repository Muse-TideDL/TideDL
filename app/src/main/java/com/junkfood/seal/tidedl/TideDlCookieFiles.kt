package com.junkfood.seal.tidedl

import android.content.Context
import android.util.Log
import com.tidedl.core.cookie.CookieVault
import java.io.File

private const val TAG = "TideDlCookieFiles"

/**
 * Vault Cookie 的临时文件租借：给 yt-dlp 的 `--cookies` 用。
 *
 * 为什么不用 `CookieVault.withTemporaryCookieFile` 的 block 形式：
 * DownloadUtil 是“先组装请求、再执行”，临时文件必须在组装与执行
 * 之间一直存在，block 包不住“组装 → 执行”两段；所以这里用
 * 手动租借（lease / release），调用方（DownloadUtil）在 try/finally
 * 里保证释放。文件本身仍由 vault 解密导出，与 withTemporaryCookieFile
 * 同款内容；release 时覆写一次再删，不留明文。
 *
 * 固定名 `cookies.txt` 的明文常驻文件已废弃（R2 禁令）：这里只写
 * cacheDir 下的随机名临时文件。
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
        val random = kotlin.random.Random.nextInt(1_000_000)
        val file = File(context.cacheDir, "tidedl-cookies-$random.txt")
        file.writeText(content)
        Log.d(TAG, "租借临时 Cookie 文件（站点=$siteKey）：${file.name}")
        return file.absolutePath
    }

    /** 归还（删除）临时文件；删不掉时先覆写再删，不留明文。 */
    fun release(path: String) {
        runCatching {
            val file = File(path)
            if (file.exists()) {
                runCatching {
                    file.writeBytes(ByteArray(256) { kotlin.random.Random.nextInt(256).toByte() })
                }
                file.delete()
            }
        }.onFailure { Log.w(TAG, "临时 Cookie 文件删除失败：$path（已尽力覆写）") }
    }
}
