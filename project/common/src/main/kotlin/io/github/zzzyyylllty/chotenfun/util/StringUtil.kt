package io.github.zzzyyylllty.chotenfun.util

import java.util.Locale

fun String.toLowerCase(): String {
    return lowercase(Locale.ROOT)
}
fun String.toUpperCase(): String {
    return uppercase(Locale.ROOT)
}