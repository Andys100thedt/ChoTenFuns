package io.github.zzzyyylllty.chotenfun.util.serialize

object CastHelper {
    fun smartCast(input: String): Any? {
        return when {
            // toIntOrNull/toLongOrNull 自带溢出检查, 无需正则不匹配位数限制
            input.matches(Regex("^-?\\d+$")) -> input.toIntOrNull() ?: input.toLongOrNull() ?: input
            input.matches(Regex("^-?\\d+\\.\\d+$")) -> input.toDoubleOrNull() ?: input // 默认为 String
            input.matches(Regex("^(true|false)$", RegexOption.IGNORE_CASE)) -> input.toBoolean()
            else -> input // 默认为 String
        }
    }
}
