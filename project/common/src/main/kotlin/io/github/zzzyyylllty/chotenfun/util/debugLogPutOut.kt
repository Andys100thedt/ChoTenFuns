package io.github.zzzyyylllty.chotenfun.util

import io.github.zzzyyylllty.chotenfun.ChoTenFun.consoleSender
import io.github.zzzyyylllty.chotenfun.ChoTenFun.devMode
import io.github.zzzyyylllty.chotenfun.logger.debugS
import org.bukkit.Bukkit

fun devLog(input: String) {
    if (devMode) debugS(input)
}

fun devMode(b: Boolean) {
    devMode = b
}