package io.github.zzzyyylllty.chotenfun.machine

/**
 * 电力数值与可视化格式化工具。
 *
 * 电力基本单位为 B (见 plan/电力系统.md); 中文环境不使用 K/M,
 * 高数值以 万B / 亿B 展示。
 */
object PowerFormat {

    private const val WAN = 10_000L
    private const val YI = 100_000_000L

    /** 负数前缀, 处理后再拼回。 */
    fun formatEnergy(amount: Long): String {
        val sign = if (amount < 0) "-" else ""
        val value = kotlin.math.abs(amount)
        return when {
            value >= YI -> formatWithUnit(value, YI, "亿B")
            value >= WAN -> formatWithUnit(value, WAN, "万B")
            else -> "$sign${value}B"
        }
    }

    private fun formatWithUnit(value: Long, unitValue: Long, unit: String): String {
        val sign = if (value < 0) "-" else ""
        val v = kotlin.math.abs(value)
        val whole = v / unitValue
        val frac = (v % unitValue) * 10 / unitValue
        return if (whole >= 100) {
            "$sign${whole}$unit"
        } else if (frac == 0L) {
            "$sign${whole}$unit"
        } else {
            "$sign$whole.$frac$unit"
        }
    }

    /**
     * 渲染文本进度条, 如 "<#7fa87a>▮▮▮▮<#6d6d76>▯▯▯▯"。
     *
     * @param filledColor 已填充部分的 MiniMessage 颜色标签
     * @param emptyColor  空置部分的 MiniMessage 颜色标签
     */
    fun renderBar(
        progress: Double,
        length: Int,
        filledColor: String = "<#7fa87a>",
        emptyColor: String = "<#6d6d76>",
        filledChar: String = "▮",
        emptyChar: String = "▯"
    ): String {
        val size = length.coerceAtLeast(1)
        val clamped = progress.coerceIn(0.0, 1.0)
        val filled = if (clamped >= 1.0) size else (clamped * size).toInt()
        val empty = size - filled
        return buildString {
            if (filled > 0) append(filledColor).append(filledChar.repeat(filled))
            if (empty > 0) append(emptyColor).append(emptyChar.repeat(empty))
        }
    }

    /** 0-100 的整型百分比。 */
    fun percent(progress: Double): Int = (progress.coerceIn(0.0, 1.0) * 100).toInt()

    /**
     * 解析 [formatEnergy] 的输出回 Long (万/亿中文字符)。
     * 无法识别时返回 0; 非中文数字串 (如 "12.3") 按浮点处理。
     */
    fun parseEnergy(text: String): Long {
        val cleaned = text.trim().removeSuffix("B")
        if (cleaned.isEmpty() || cleaned == "-") return 0L
        val negative = cleaned.startsWith("-")
        val body = cleaned.removePrefix("-")
        return when {
            body.endsWith("亿") -> (body.removeSuffix("亿").toDoubleOrNull()?.times(YI))?.toLong() ?: 0L
            body.endsWith("万") -> (body.removeSuffix("万").toDoubleOrNull()?.times(WAN))?.toLong() ?: 0L
            else -> body.toLongOrNull() ?: 0L
        }.let { if (negative) -it else it }
    }
}
