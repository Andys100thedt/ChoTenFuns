package io.github.zzzyyylllty.chotenfun.util

import io.github.zzzyyylllty.chotenfun.ChoTenFun.config
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextDecoration
import kotlin.collections.component1
import kotlin.collections.component2

fun String.toComponent(): Component {
    return mmUtil.deserialize(this)
}
fun String.toComponentJson(): String {
    return mmJsonUtil.serialize(this.toComponent())
}

fun List<String>.toComponent(): List<Component> {
    return if (config.getBoolean("performance.adventure.use-split-replace-list-serialize", false)) listOf(mmUtil.deserialize(this.joinToString("<br>"))) else this.map { mmUtil.deserialize(it) }
}

/** 无斜体组件 (菜单 lore 用; § 字符串直接当 legacy 解析)。 */
fun noItalicComponent(text: String): Component =
    mmUtil.deserialize(text).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)

fun Any?.serializeComponent(): Any? {
    return when (val input = this) {
        is Map<*, *> -> input.map { (k, v) ->
            k.toString() to v.serializeComponent()
        }.toMap() // 直接使用 map 和 toMap

        is List<*> -> input.map { it.serializeComponent() } // 使用 map

        is String -> input.toComponent()

        else -> input
    }
}