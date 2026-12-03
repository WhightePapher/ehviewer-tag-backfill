package com.whightepapher.ehlocal.core

/** `.ehviewer`（EhViewer 的 SpiderInfo）解析结果。 */
data class SpiderInfo(
    val gid: Long,
    val token: String?,
    val pages: Int?,
    val version: Int,
)

/**
 * 解析下载目录里的隐藏文件 `.ehviewer`。
 *
 * 格式（与 ehbackfill.py 的 parse_ehviewer 保持同一语义）：
 *  - v2：第 1 行 `VERSION=2`，第 3 行 gid，第 4 行 token，第 8 行 pages
 *  - v1：无 VERSION 行，第 2 行 gid，第 3 行 token，第 6 行 pages
 *
 * 解析失败（行数不足 / gid 非法 / token 为空）返回 null，由调用方用目录名兜底。
 * pages 解析失败时只丢页数，不丢 gid/token —— 页面数不影响检索。
 */
object SpiderInfoParser {

    private val DIR_GID = Regex("^(\\d{3,})-")

    fun parse(text: String): SpiderInfo? {
        val lines = text.split('\n').map { it.trimEnd('\r', ' ', '\t') }
        if (lines.size < 4) return null
        val head = lines[0].trim()
        val info = if (head.startsWith("VERSION")) {
            // 真实文件头是 `VERSION2`（EhViewer 原生实现是 substring("VERSION".length())，不吃等号），
            // 也兼容 `VERSION=2`。
            val ver = head.removePrefix("VERSION").removePrefix("=").trim()
            if (ver != "2") return null
            read(lines, gidIndex = 2, tokenIndex = 3, pagesIndex = 7, version = 2)
        } else {
            read(lines, gidIndex = 1, tokenIndex = 2, pagesIndex = 5, version = 1)
        }
        return info?.takeIf { !it.token.isNullOrBlank() }
    }

    /** 目录名兜底：`1234567-标题` 的前缀就是 gid。 */
    fun gidFromDirName(dirName: String): Long? =
        DIR_GID.find(dirName)?.groupValues?.get(1)?.toLongOrNull()

    private fun read(lines: List<String>, gidIndex: Int, tokenIndex: Int, pagesIndex: Int, version: Int): SpiderInfo? {
        val gid = lines.getOrNull(gidIndex)?.trim()?.toLongOrNull() ?: return null
        if (gid <= 0) return null
        val token = lines.getOrNull(tokenIndex)?.trim()
        val pages = lines.getOrNull(pagesIndex)?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        return SpiderInfo(gid = gid, token = token, pages = pages, version = version)
    }
}
