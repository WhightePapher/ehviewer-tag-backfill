package com.whightepapher.ehlocal.core

/**
 * 从绿e（[Ehviewer_CN_SXJ](https://github.com/xiaojieonly/Ehviewer_CN_SXJ)，包名 `com.xjs.ehviewer`）
 * 的 `eh.db` 或 `{"version":1,"source":"ehviewer_sxj",...}` JSON 里离线导入标签/分类。
 *
 * 纯逻辑层：不 import 任何 Android API，也不发网络请求。整条导入链路（读文件 → 解析 → 和本地库
 * 合并 → 落库）零网络，剩下的 939 本才需要走 gdata。
 */

/**
 * SXJ `DOWNLOADS.CATEGORY` 是**位标志**，不是枚举序号。
 *
 * 常量与 `EhUtils.getCategory(int)` 的查表顺序取自 SXJ 源码
 * `app/src/main/java/com/hippo/ehviewer/client/EhConfig.java`（MISC=0x1 … WESTERN=0x200）
 * 与 `EhUtils.kt`（CATEGORY_VALUES 末尾是 UNKNOWN=0x400）。主人真库 1710 条的分布
 * （2:936 / 256:617 / 4:131 / 8:15 / 32:5 / 16:2 / 1:3 / 1024:1）与这份表一一对得上。
 *
 * 未列出的值一律归 `Unknown`，**不要**回退成 Doujinshi —— 那会让类型筛选整体偏一类。
 */
object SxjCategory {

    const val MISC = 0x1
    const val DOUJINSHI = 0x2
    const val MANGA = 0x4
    const val ARTIST_CG = 0x8
    const val GAME_CG = 0x10
    const val IMAGE_SET = 0x20
    const val COSPLAY = 0x40
    const val ASIAN_PORN = 0x80
    const val NON_H = 0x100
    const val WESTERN = 0x200
    const val UNKNOWN = 0x400

    /** 显示名用 e-hentai 的正式写法，和 gdata 返回的 category 字符串一致，筛选器才能合并成一组。 */
    const val NAME_MISC = "Misc"
    const val NAME_DOUJINSHI = "Doujinshi"
    const val NAME_MANGA = "Manga"
    const val NAME_ARTIST_CG = "Artist CG"
    const val NAME_GAME_CG = "Game CG"
    const val NAME_IMAGE_SET = "Image Set"
    const val NAME_COSPLAY = "Cosplay"
    const val NAME_ASIAN_PORN = "Asian Porn"
    const val NAME_NON_H = "Non-H"
    const val NAME_WESTERN = "Western"
    const val NAME_UNKNOWN = "Unknown"

    fun fromBits(bits: Int?): String? = when (bits) {
        null -> null
        MISC -> NAME_MISC
        DOUJINSHI -> NAME_DOUJINSHI
        MANGA -> NAME_MANGA
        ARTIST_CG -> NAME_ARTIST_CG
        GAME_CG -> NAME_GAME_CG
        IMAGE_SET -> NAME_IMAGE_SET
        COSPLAY -> NAME_COSPLAY
        ASIAN_PORN -> NAME_ASIAN_PORN
        NON_H -> NAME_NON_H
        WESTERN -> NAME_WESTERN
        else -> NAME_UNKNOWN
    }

    /** JSON 里直接写字符串（`"category":"Doujinshi"`）：兼容 SXJ 源码里的 `artistcg` / `imageset` 等写法。 */
    fun fromName(name: String?): String? {
        if (name.isNullOrBlank()) return null
        val key = name.trim().lowercase().replace(" ", "").replace("_", "")
        return when (key) {
            "misc" -> NAME_MISC
            "doujinshi" -> NAME_DOUJINSHI
            "manga" -> NAME_MANGA
            "artistcg", "artistcgset", "artistcgsets" -> NAME_ARTIST_CG
            "gamecg", "gamecgset", "gamecgsets" -> NAME_GAME_CG
            "imageset", "imagesets" -> NAME_IMAGE_SET
            "cosplay" -> NAME_COSPLAY
            "asianporn" -> NAME_ASIAN_PORN
            "non-h", "nonh" -> NAME_NON_H
            "western" -> NAME_WESTERN
            else -> NAME_UNKNOWN
        }
    }

    fun of(bits: Int?, name: String? = null): String? =
        if (bits != null) fromBits(bits) else fromName(name)
}

/**
 * `Gallery_Tags` 一个命名空间一列，值是逗号分隔的标签（**不带**命名空间前缀）。
 * 里面会出现 SXJ 写的字面值 `None`，必须当成空。
 */
object SxjTags {

    /** 真正的标签命名空间列（`ROWS` / `LOCATION` / `CREATE_TIME` / `UPDATE_TIME` 不是标签）。 */
    val NAMESPACES = listOf(
        "artist", "cosplayer", "character", "female", "group", "language",
        "male", "misc", "mixed", "other", "parody", "reclass",
    )

    /** SXJ 对空列写的字符串。 */
    const val NONE = "None"

    fun isEmptyCell(raw: Any?): Boolean {
        val text = raw?.toString()?.trim().orEmpty()
        return text.isEmpty() || text.equals(NONE, ignoreCase = true)
    }

    fun parseColumn(namespace: String, raw: Any?): List<TagRef> {
        if (isEmptyCell(raw)) return emptyList()
        val ns = namespace.trim().lowercase()
        if (ns.isEmpty()) return emptyList()
        return raw.toString().split(',').mapNotNull { piece ->
            val name = piece.trim().lowercase()
            if (name.isEmpty() || name == NONE.lowercase()) null else TagRef(ns, name)
        }
    }

    /** JSON 里的单个标签 `"female:big breasts"`。 */
    fun parseTag(raw: String?): TagRef? {
        val text = HtmlText.unescape(raw.orEmpty()).trim()
        if (text.isEmpty() || text.equals(NONE, ignoreCase = true)) return null
        val colon = text.indexOf(':')
        val namespace = if (colon <= 0) "other" else text.substring(0, colon).trim().lowercase()
        val name = if (colon <= 0) text.lowercase() else text.substring(colon + 1).trim().lowercase()
        if (name.isEmpty() || namespace.isEmpty() || name == NONE.lowercase()) return null
        return TagRef(namespace, name)
    }

    fun unique(tags: Collection<TagRef>): List<TagRef> {
        val seen = LinkedHashMap<String, TagRef>()
        for (tag in tags) seen.putIfAbsent(tag.key, tag)
        return seen.values.toList()
    }

    /** 固定顺序（命名空间按界面分组顺序，再按名字）：重复导入不会因为顺序不同而“改动”数据。 */
    fun sorted(tags: Collection<TagRef>): List<TagRef> = unique(tags).sortedWith(
        compareBy({ Namespaces.rank(it.namespace) }, { it.namespace }, { it.name })
    )

    fun merge(existing: Collection<TagRef>, imported: Collection<TagRef>): List<TagRef> =
        sorted(existing + imported)
}

/** 数据源里的一条：一个 gid 的 token / 标题 / 分类位标志 / 标签。 */
data class SxjGallery(
    val gid: Long,
    val token: String? = null,
    val title: String? = null,
    val titleJpn: String? = null,
    val categoryBits: Int? = null,
    val categoryName: String? = null,
    val tags: List<TagRef> = emptyList(),
) {
    val category: String? get() = SxjCategory.of(categoryBits, categoryName)

    fun merge(other: SxjGallery): SxjGallery = SxjGallery(
        gid = gid,
        token = token ?: other.token,
        title = title ?: other.title,
        titleJpn = titleJpn ?: other.titleJpn,
        categoryBits = categoryBits ?: other.categoryBits,
        categoryName = categoryName ?: other.categoryName,
        tags = SxjTags.unique(tags + other.tags),
    )
}

/** `DOWNLOADS` + `Gallery_Tags` 的原始行（列名 → 值），Android Cursor 与 JVM/JDBC 都能喂。 */
object SxjDbRows {

    fun build(downloads: List<Map<String, Any?>>, tagRows: List<Map<String, Any?>>): List<SxjGallery> {
        val byGid = LinkedHashMap<Long, SxjGallery>()
        fun upsert(row: SxjGallery) {
            byGid[row.gid] = byGid[row.gid]?.merge(row) ?: row
        }

        for (raw in downloads) {
            val row = normalize(raw)
            val gid = number(row["GID"])?.toLong() ?: continue
            upsert(
                SxjGallery(
                    gid = gid,
                    token = text(row["TOKEN"]),
                    title = text(row["TITLE"]),
                    titleJpn = text(row["TITLE_JPN"]),
                    categoryBits = number(row["CATEGORY"])?.toInt(),
                )
            )
        }

        for (raw in tagRows) {
            val row = normalize(raw)
            val gid = number(row["GID"])?.toLong() ?: continue
            val tags = ArrayList<TagRef>()
            for (namespace in SxjTags.NAMESPACES) {
                if (!row.containsKey(namespace.uppercase())) continue
                tags += SxjTags.parseColumn(namespace, row[namespace.uppercase()])
            }
            upsert(SxjGallery(gid = gid, tags = tags))
        }

        return byGid.values.toList()
    }

    private fun normalize(row: Map<String, Any?>): Map<String, Any?> =
        row.entries.associate { it.key.uppercase() to it.value }

    private fun text(value: Any?): String? {
        val text = value?.toString()?.trim().orEmpty()
        return if (text.isEmpty() || text.equals(SxjTags.NONE, ignoreCase = true)) null else text
    }

    private fun number(value: Any?): Number? = when (value) {
        is Number -> value
        is String -> value.trim().toLongOrNull()
        else -> null
    }
}

/** `{"version":1,"source":"ehviewer_sxj","galleries":[…]}`。 */
object SxjJson {

    const val VERSION = 1
    const val SOURCE = "ehviewer_sxj"

    fun parse(text: String): List<SxjGallery> {
        val root = Json.parse(text) as? Map<*, *>
            ?: throw IllegalArgumentException("不是合法的 JSON 对象")
        val list = root["galleries"] as? List<*>
            ?: throw IllegalArgumentException("JSON 里没有 galleries 数组")
        return list.mapNotNull { entry ->
            val obj = entry as? Map<*, *> ?: return@mapNotNull null
            val gid = Json.long(obj["gid"]) ?: return@mapNotNull null
            SxjGallery(
                gid = gid,
                token = clean(Json.string(obj["token"])),
                title = clean(Json.string(obj["title"])),
                titleJpn = clean(Json.string(obj["title_jpn"])),
                categoryName = clean(Json.string(obj["category"])),
                tags = Json.array(obj["tags"]).mapNotNull { tag -> SxjTags.parseTag(Json.string(tag)) },
            )
        }
    }

    private fun clean(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() && !it.equals(SxjTags.NONE, ignoreCase = true) }
}

/** 本地库的一行（只读快照，导入计划用）。 */
data class LocalGallery(
    val dirname: String,
    val gid: Long,
    val token: String?,
    val title: String?,
    val titleJpn: String?,
    val category: String?,
    val tags: List<TagRef>,
    val tagState: Int,
    val source: String,
)

/** 要写回的一行；`null` = 保持原值不覆盖。 */
data class GalleryUpdate(
    val dirname: String,
    val tags: List<TagRef>,
    val title: String? = null,
    val titleJpn: String? = null,
    val category: String? = null,
    val token: String? = null,
    val tagState: Int,
)

data class ImportSummary(
    /** 数据源里能在本地库里找到的 gid 数。 */
    val matched: Int,
    /** 导入后带导入标签的行数（= `tag_state = 3` 的行数，重复导入不变）。 */
    val tagged: Int,
    /** token 由导入提供的行数（本地原本没有 token，重复导入不变）。 */
    val tokens: Int,
    /** 数据源里本地库没有的 gid 数。 */
    val skipped: Int,
    /** 本次实际写入的行数。 */
    val rows: Int,
) {
    val message: String
        get() = "导入完成：匹配 $matched 本 / 新增标签 $tagged / 补齐 token $tokens / 跳过（库里没有）$skipped"
}

data class ImportPlan(val updates: List<GalleryUpdate>, val summary: ImportSummary)

/** 把数据源和本地库按 gid 对齐，算出要写回什么（不碰数据库，纯函数）。 */
object SxjImporter {

    fun plan(source: List<SxjGallery>, local: List<LocalGallery>): ImportPlan {
        // 同一个 gid 可能在数据源里出现两次（DOWNLOADS + Gallery_Tags 已合并，但 JSON 可能重复）
        val merged = LinkedHashMap<Long, SxjGallery>()
        for (item in source) {
            merged[item.gid] = merged[item.gid]?.merge(item) ?: item
        }

        val byGid = local.groupBy { it.gid }
        val updates = ArrayList<GalleryUpdate>()
        var matched = 0
        var tagged = 0
        var tokens = 0
        var skipped = 0

        for ((gid, src) in merged) {
            val rows = byGid[gid]
            if (rows.isNullOrEmpty()) {
                skipped++
                continue
            }
            matched++
            for (row in rows) {
                val tags = SxjTags.merge(row.tags, src.tags)
                val tagState = when {
                    // 已经由 gdata 抓全的，不要降级成“导入”
                    row.tagState == LibraryItem.TAG_OK -> LibraryItem.TAG_OK
                    src.tags.isNotEmpty() -> LibraryItem.TAG_IMPORTED
                    else -> row.tagState
                }
                val token = src.token?.takeIf { it.isNotBlank() && row.token.isNullOrBlank() }
                val title = src.title?.takeIf { it.isNotBlank() && row.title.isNullOrBlank() }
                val titleJpn = src.titleJpn?.takeIf { it.isNotBlank() && row.titleJpn.isNullOrBlank() }
                val category = src.category?.takeIf { row.category.isNullOrBlank() }

                if (tagState == LibraryItem.TAG_IMPORTED) tagged++
                // 稳定计数：token 现在等于数据源里的 token，且这一行没有 `.ehviewer`（本地扫描拿不到 token）
                val currentToken = token ?: row.token
                if (!src.token.isNullOrBlank() &&
                    row.source != FileLibraryScan.SOURCE_EHV &&
                    currentToken == src.token
                ) {
                    tokens++
                }

                updates += GalleryUpdate(
                    dirname = row.dirname,
                    tags = tags,
                    title = title,
                    titleJpn = titleJpn,
                    category = category,
                    token = token,
                    tagState = tagState,
                )
            }
        }

        return ImportPlan(
            updates = updates,
            summary = ImportSummary(
                matched = matched,
                tagged = tagged,
                tokens = tokens,
                skipped = skipped,
                rows = updates.size,
            ),
        )
    }
}
