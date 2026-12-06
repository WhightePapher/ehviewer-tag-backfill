package com.whightepapher.ehlocal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 密码校验：只接受**恰好 4 位 ASCII 数字**；`0000` 也算合法（主人要求能设 0000）。
 * 文案上只回显「密码 4 位」，永远不带出具体数字。
 */
class ExportPasswordTest {

    @Test
    fun `accepts exactly four digits including 0000`() {
        assertTrue(ExportPassword.isValid("0000"))
        assertTrue(ExportPassword.isValid("1234"))
        assertTrue(ExportPassword.isValid("9999"))
    }

    @Test
    fun `rejects wrong length`() {
        assertFalse(ExportPassword.isValid(null))
        assertFalse(ExportPassword.isValid(""))
        assertFalse(ExportPassword.isValid("1"))
        assertFalse(ExportPassword.isValid("123"))
        assertFalse(ExportPassword.isValid("12345"))
        assertFalse(ExportPassword.isValid("123456"))
    }

    @Test
    fun `rejects anything that is not an ascii digit`() {
        assertFalse(ExportPassword.isValid("12a4"))
        assertFalse(ExportPassword.isValid("abcd"))
        assertFalse(ExportPassword.isValid("12 4"))
        assertFalse(ExportPassword.isValid(" 123"))
        assertFalse(ExportPassword.isValid("123 "))
        assertFalse(ExportPassword.isValid("-123"))
        assertFalse(ExportPassword.isValid("+123"))
        // 全角数字不算：zip4j 的密码是字节，全角字符在 PC 上根本敲不出来
        assertFalse(ExportPassword.isValid("１２３４"))
    }

    @Test
    fun `parse normalises to null unless valid`() {
        assertEquals("0000", ExportPassword.parse("0000"))
        assertEquals("1234", ExportPassword.parse("1234"))
        assertNull(ExportPassword.parse("123"))
        assertNull(ExportPassword.parse("12a4"))
        assertNull(ExportPassword.parse(null))
    }

    @Test
    fun `label never echoes the digits`() {
        assertEquals("密码", ExportPassword.label(null))
        assertEquals("密码 4 位", ExportPassword.label("0000"))
        assertEquals("密码 4 位", ExportPassword.label("1234"))
        assertFalse(ExportPassword.label("1234").contains("1234"))
    }
}
