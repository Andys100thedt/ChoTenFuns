package io.github.zzzyyylllty.chotenfun.util.minimessage

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer

fun List<Any?>.legacyToMiniMessage(): List<Any?> {
    // `(this as? List<String>)` never fails at runtime (generic erasure), so the
    // old null-check guard passed through mixed lists and crashed with a
    // ClassCastException at the implicit String checkcast. Convert per element
    // and keep non-String entries untouched instead.
    return map { element -> (element as? String)?.legacyToMiniMessage() ?: element }
}

/** 颜色/格式代码 -> MiniMessage 标签 (预构建, 避免每次调用重建) */
private val COLOR_TAGS: Map<Char, String> = mapOf(
    '0' to "<#2b2b33>",
    '1' to "<#4a5a7d>",
    '2' to "<#5a7a5c>",
    '3' to "<#4a7a78>",
    '4' to "<#7d5151>",
    '5' to "<#6b5a84>",
    '6' to "<#c2a06a>",
    '7' to "<#9a9aa2>",
    '8' to "<#6d6d76>",
    '9' to "<#7289b5>",
    'a' to "<#7fa87a>",
    'b' to "<#6fb3b0>",
    'c' to "<#c4797a>",
    'd' to "<#b394c7>",
    'e' to "<#d6c68a>",
    'f' to "<#e4e4e8>",
    // 格式代码合并进同一张表, 一次扫描完成替换
    'k' to "<obfuscated>",
    'l' to "<bold>",
    'm' to "<strikethrough>",
    'n' to "<underlined>",
    'o' to "<italic>",
)

private val RESET_TAG = "<reset>"

// 正则只编译一次 (原先每个物品名/lore 行都要重编译 9 个 Regex)
private val LEGACY_HEX = Regex("&x((&[0-9a-fA-F]){6})")
private val MODERN_HEX = Regex("&#([0-9a-fA-F]{6})")
// 颜色 (&0-9,&a-f) + 格式 (&k-o) + 重置 (&r) 用同一条正则一次扫描
private val COLOR_CODE = Regex("[&§]([0-9a-fk-orA-FK-OR])")

/** 旧式颜色/格式/重置代码 -> MiniMessage 标签 */
private fun tagFor(code: Char): String? = when {
    code == 'r' || code == 'R' -> RESET_TAG
    else -> COLOR_TAGS[code.lowercaseChar()]
}

fun String.legacyToMiniMessage(): String {
    var text = this
    if (!text.contains('&') && !text.contains('§')) return text

    // 1. 旧版 Hex 颜色代码 &x&6&6&c&c&f&f (固定6个16进制字符)
    text = LEGACY_HEX.replace(text) { matchResult ->
        if (isInsidePlaceholder(text, matchResult.range)) {
            matchResult.value
        } else {
            val hexChars = matchResult.groupValues[1].chunked(2).joinToString("") { it.substring(1) }
            "<#$hexChars>"
        }
    }

    // 2. 现代 Hex: &#6fb3b0
    text = MODERN_HEX.replace(text) { matchResult ->
        if (isInsidePlaceholder(text, matchResult.range)) {
            matchResult.value
        } else {
            "<#${matchResult.groupValues[1].lowercase()}>"
        }
    }

    // 3. 颜色 + 格式 + 重置代码一次扫描 (&0-9, &a-f, &k-o, &r)
    text = COLOR_CODE.replace(text) { matchResult ->
        if (isInsidePlaceholder(text, matchResult.range)) {
            matchResult.value
        } else {
            // 捕获组恒为单字符, firstOrNull 只为空安全兜底
            matchResult.groupValues[1].firstOrNull()?.let { tagFor(it) } ?: matchResult.value
        }
    }

    return text
}

fun isInsidePlaceholder(text: String, range: IntRange): Boolean {
    val start = text.lastIndexOf('{', range.first)
    val end = text.indexOf('}', range.last)

    return start != -1 && end != -1 && start < range.first && end > range.last
}
