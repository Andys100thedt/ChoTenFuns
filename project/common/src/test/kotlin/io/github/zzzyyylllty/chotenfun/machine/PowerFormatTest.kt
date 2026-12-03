package io.github.zzzyyylllty.chotenfun.machine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PowerFormatTest {

    @Test
    fun `basic unit is B`() {
        assertEquals("0B", PowerFormat.formatEnergy(0L))
        assertEquals("9999B", PowerFormat.formatEnergy(9_999L))
        assertEquals("-1B", PowerFormat.formatEnergy(-1L))
    }

    @Test
    fun `wan unit for 10k and above`() {
        assertEquals("1万B", PowerFormat.formatEnergy(10_000L))
        assertEquals("1.5万B", PowerFormat.formatEnergy(15_000L))
        // 整数部分 >= 100 时舍去小数 (9999.x 万 -> 9999万)
        assertEquals("9999万B", PowerFormat.formatEnergy(99_999_000L))
    }

    @Test
    fun `yi unit for 100M and above`() {
        assertEquals("1亿B", PowerFormat.formatEnergy(100_000_000L))
        assertEquals("1.2亿B", PowerFormat.formatEnergy(120_000_000L))
        assertEquals("150亿B", PowerFormat.formatEnergy(15_000_000_000L))
    }

    @Test
    fun `bar rendering`() {
        assertEquals("<#7fa87a>▮▮▮▮", PowerFormat.renderBar(1.0, 4))
        assertEquals("<#6d6d76>▯▯▯▯", PowerFormat.renderBar(0.0, 4))
        assertEquals("<#7fa87a>▮▮<#6d6d76>▯▯", PowerFormat.renderBar(0.5, 4))
        // 越界夹紧
        assertEquals("<#7fa87a>▮▮", PowerFormat.renderBar(2.0, 2))
        assertEquals("<#6d6d76>▯▯", PowerFormat.renderBar(-1.0, 2))
    }

    @Test
    fun `percent clamps`() {
        assertEquals(0, PowerFormat.percent(-0.5))
        assertEquals(50, PowerFormat.percent(0.5))
        assertEquals(100, PowerFormat.percent(1.5))
    }
}
