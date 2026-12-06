package com.whightepapher.ehlocal.core

/**
 * 导出密码：**恰好 4 位数字**（`0000` 也算合法，方便测试与顺手一用）。
 *
 * 这不是「安全加密」，只是「防随手打开」：
 *  - 加密方式是 ZipCrypto（传统 PKWARE 加密，zip4j 的 [net.lingala.zip4j.model.enums.EncryptionMethod.ZIP_STANDARD]），
 *    **不是 AES-256** —— Windows 资源管理器原生只认 ZipCrypto，主人会在 PC 上直接双击打开；
 *    AES 的包资源管理器虽然会弹密码框，但那一步之后就打不开了。
 *  - ZipCrypto 本身是已知可破的弱加密，四位数字一共一万种组合，暴力几秒的事。
 *    所以这里只做「格式校验」，不做强度校验：拦的是输错一位、手滑点了确定。
 *
 * 密码只在**本次选择模式会话**内存在：不写 SharedPreferences、不落库、不进日志，
 * 退出选择模式（或导出结束）就清空（见 `LibraryScreen` 里 `LaunchedEffect(selection.active)`）。
 */
object ExportPassword {

    /** 位数：四位数字，不多不少。 */
    const val LENGTH = 4

    /** 是否是恰好 4 位、且每一位都是 ASCII 数字。 */
    fun isValid(raw: String?): Boolean =
        raw != null && raw.length == LENGTH && raw.all { it in '0'..'9' }

    /** 合法就返回原值，否则 null（UI 的「确定」置灰条件就是这个）。 */
    fun parse(raw: String?): String? = raw?.takeIf(::isValid)

    /**
     * 密码按钮上的文字：设置后只显示「密码 4 位」，**不回显具体数字**
     * （选择模式常常在公共场合滑，屏幕上的数字就是密码本身）。
     */
    fun label(password: String?): String =
        if (isValid(password)) "密码 $LENGTH 位" else "密码"
}
